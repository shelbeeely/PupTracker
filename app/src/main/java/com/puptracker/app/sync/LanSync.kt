package com.puptracker.app.sync

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.Build
import android.text.TextUtils
import android.util.Log
import com.puptracker.app.BuildConfig
import com.puptracker.app.mesh.CommunityRelayClient
import com.puptracker.app.mesh.MeshCoordinator
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.DatagramSocket
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Direct phone-to-phone pairing and sync over local Wi-Fi, IPv6/UDP/TCP hole punching,
 * and self-hosted PupRelay meeting slots + always-on mailbox lines.
 */
class LanSync(
    context: Context,
    private val listener: Listener,
    private val allowLoopback: Boolean
) {
    interface Listener {
        fun onSyncEvent(type: String, data: JSONObject)
        @Throws(Exception::class)
        fun mergeFromPartner(peer: String, payloadJson: String): String
    }

    private class Work(val peer: String) {
        var payload: String? = null
        val media = ArrayList<String>()
        var test: Boolean = false
        var since: Long = System.currentTimeMillis()
        fun done(): Boolean = payload == null && media.isEmpty() && !test
    }

    private class Route(val pipe: Pipe, val session: Boolean, val via: String) {
        constructor(socket: Socket, session: Boolean, via: String) : this(Pipe.of(socket), session, via)
        fun close() = pipe.close()
    }

    private class Punched(val pipe: Pipe, val via: String)

    private val ctx: Context = context.applicationContext
    private val random = SecureRandom()
    private val io = Executors.newSingleThreadExecutor()
    private val handlers = Executors.newFixedThreadPool(2)
    private val publicHandlers = Executors.newFixedThreadPool(2)
    private val mergeLock = Any()
    private val remoteLock = Any()
    private val publicLock = Any()

    private var server: ServerSocket? = null
    private var serverThread: Thread? = null
    @Volatile
    private var foreground = false
    @Volatile
    private var background = false
    @Volatile
    private var pairingCode: String? = null
    @Volatile
    private var pairingExpires: Long = 0
    @Volatile
    private var pairingFailures = 0
    @Volatile
    private var myInfoJson = "{}"
    @Volatile
    private var pairPipe: Pipe? = null

    private val replay = RemoteLink.ReplayCache(1024)
    private val relayPhone = SyncCrypto.randomBytes(random, RelayLink.PHONE_LEN)
    @Volatile
    private var relayState = ""
    private val pairTrace = ArrayDeque<PairTraceItem>()
    private val publicActive = AtomicInteger()
    private var publicMinute = 0L
    private var publicCount = 0
    private val pending = HashMap<String, Work>()
    private var punchThread: Thread? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var remoteTestMode = false
    private val lastRoutes = ConcurrentHashMap<String, String>()
    private val lastSentInfo = ConcurrentHashMap<String, String>()
    private val lastSentInfoAt = ConcurrentHashMap<String, Long>()
    @Volatile
    private var lastSeenInfo = ""
    @Volatile
    private var lastActiveAt = System.currentTimeMillis()
    @Volatile
    private var wakeScheduledFor = 0L
    @Volatile
    private var lastNetwork: Network? = null

    @Volatile
    private var invite: RemotePair.Invite? = null
    @Volatile
    private var inviteReplyInfo: String? = null
    @Volatile
    private var inviteAttempts = 0
    @Volatile
    private var inviteWrongKnocks = 0
    @Volatile
    private var joining: RemotePair.Invite? = null
    @Volatile
    private var joinReply: String? = null
    private val pairingBusy = AtomicBoolean()
    private val sasAnswer = LinkedBlockingQueue<Boolean>()
    @Volatile
    private var pendingSas: JSONObject? = null
    @Volatile
    private var sasShown = false
    @Volatile
    private var sasNearby = false
    private var pairThread: Thread? = null
    private val meeting: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    @Volatile
    private var punchMode = "auto"

    private class PairTraceItem(var time: String, val text: String, var count: Int)

    private val mailbox = LanSyncMailbox(ctx, random, this, mergeLock, object : LanSyncMailbox.Callbacks {
        override fun remoteOn(): Boolean = this@LanSync.remoteOn()
        override fun isPaired(): Boolean = this@LanSync.isPaired()
        override fun isForeground(): Boolean = foreground
        override fun isBackground(): Boolean = background
        override fun isPunchAlive(): Boolean = punchThread?.isAlive == true
        override fun isPeer(id: String): Boolean = this@LanSync.isPeer(id)
        override fun peers(): List<String> = this@LanSync.peers()
        override fun loadKey(peer: String): ByteArray? = LanSyncStore.loadKey(ctx, peer)
        override fun relaysForPeer(peer: String): List<String> = relaysFor(peerInfo(peer))
        override fun relayTargets(relays: List<String>): List<InetSocketAddress> = LanSync.relayTargets(relays)
        override fun myRelays(): List<String> = this@LanSync.myRelays()
        override fun markActive(now: Long) { lastActiveAt = now }
        override fun setLastRoute(peer: String, via: String) { lastRoutes[peer] = via }
        override fun onMergeFromPartner(peer: String, payloadJson: String): String =
            listener.mergeFromPartner(peer, payloadJson)
        override fun hasWaitingWork(peer: String): Boolean = synchronized(remoteLock) { pending.containsKey(peer) }
        override fun waitingPayload(peer: String): String? = synchronized(remoteLock) { pending[peer]?.payload }
        override fun clearWaitingPayload(peer: String, expectedPayload: String) = synchronized(remoteLock) {
            val w = pending[peer]
            if (w != null && w.payload === expectedPayload) w.payload = null
            if (w != null && w.done()) pending.remove(peer)
        }
        override fun pendingPeersSnapshot(): List<String> = synchronized(remoteLock) { ArrayList(pending.keys) }
        override fun meetNow(peer: String) = this@LanSync.meetNow(peer)
        override fun emit(type: String, vararg kv: String) = this@LanSync.emit(type, *kv)
        override fun communityClient(): CommunityRelayClient = MeshCoordinator.get(ctx).communityRelays
        override fun autoCommunityFallbackOn(): Boolean = MeshCoordinator.get(ctx).communityRelays.enabled
    })

    private val discovery = LanSyncDiscovery(ctx, allowLoopback, this, object : LanSyncDiscovery.Callbacks {
        override fun serverPort(): Int? = server?.let { if (!it.isClosed) it.localPort else null }
        override fun peers(): List<String> = this@LanSync.peers()
        override fun isPeer(id: String): Boolean = this@LanSync.isPeer(id)
        override fun loadKey(peer: String): ByteArray? = LanSyncStore.loadKey(ctx, peer)
        override fun isForeground(): Boolean = foreground
        override fun isBackground(): Boolean = background
        override fun allCovered(): Boolean = mailbox.allCovered()
        override fun activeInvite(): RemotePair.Invite? = this@LanSync.activeInvite()
        override fun onPeerResolved(peer: String, host: String, port: Int) {
            LanSyncStore.peerPrefs(ctx, peer).edit().putString("peerHost", host).putInt("peerPort", port).apply()
        }
        override fun emit(type: String, vararg kv: String) = this@LanSync.emit(type, *kv)
    })

    init {
        LanSyncStore.migrateSinglePeer(ctx)
    }

    private fun prefs() = LanSyncStore.prefs(ctx)
    private fun peerPrefs(id: String) = LanSyncStore.peerPrefs(ctx, id)
    private fun loadKey(peer: String) = LanSyncStore.loadKey(ctx, peer)
    private fun parseAllowedHost(host: String?) = LanSyncStore.parseAllowedHost(host, allowLoopback)
    private fun isAllowedPeer(a: InetAddress?) = LanSyncStore.isAllowedPeer(a, allowLoopback)

    @Synchronized
    fun peers(): List<String> = LanSyncStore.peers(ctx)

    @Synchronized
    fun isPaired(): Boolean {
        for (id in peers()) {
            val k = loadKey(id)
            if (k != null) {
                SyncCrypto.wipe(k)
                return true
            }
        }
        return false
    }

    private fun isPeer(id: String?): Boolean = id != null && peers().contains(id)

    @Synchronized
    fun status(): String {
        val o = JSONObject()
        try {
            val list = JSONArray()
            for (id in peers()) {
                val p = peerPrefs(id)
                if (!p.contains("key")) continue
                val q = JSONObject().apply {
                    put("deviceId", id)
                    put("name", p.getString("peerName", ""))
                    put("role", p.getString("peerRole", "solo"))
                    put("host", p.getString("peerHost", ""))
                    put("port", p.getInt("peerPort", DEFAULT_PORT))
                    put("lastSync", p.getLong("lastSync", 0))
                    put("pairedAt", p.getLong("pairedAt", 0))
                    put("remote", peerRemoteStatus(id))
                }
                list.put(q)
            }
            o.put("paired", list.length() > 0)
            o.put("peers", list)
            o.put("maxPeers", MAX_PEERS)
            o.put("remote", remoteStatus())
            val inv = activeInvite()
            if (discovery.inviteNearby && inv == null && discovery.nearbyJoin == null) stopNearbyLocked()
            if (discovery.inviteNearby || discovery.nearbyJoin != null) {
                val nb = JSONObject()
                discovery.nearbyJoin?.let { nb.put("joining", it.name) }
                inv?.let { nb.put("expiresAt", it.expiresAt) }
                val found = JSONArray()
                for (n in discovery.nearbyFound.values) {
                    if (n.invite.expired(System.currentTimeMillis())) continue
                    found.put(JSONObject().apply { put("key", n.key); put("name", n.name) })
                }
                nb.put("found", found)
                if (allowLoopback && inv != null) {
                    nb.put("debugInvite", RemotePair.encodeNearby(inv))
                    nb.put("debugPort", server?.localPort ?: DEFAULT_PORT)
                }
                o.put("nearby", nb)
            } else if (inv != null) {
                o.put("remoteInvite", JSONObject().apply {
                    put("invite", RemotePair.encodeInvite(inv))
                    put("expiresAt", inv.expiresAt)
                    put("hasReply", inviteReplyInfo != null)
                    put("trace", traceJson())
                })
            }
            val j = joining
            if (j != null && discovery.nearbyJoin == null) {
                o.put("remoteJoin", JSONObject().apply {
                    put("expiresAt", j.expiresAt)
                    if (joinReply != null) put("reply", joinReply)
                    val hostInfo = RemoteLink.parse(j.info, remoteTestMode)
                    if (hostInfo != null && hostInfo.relays.isNotEmpty()) put("relays", JSONArray(hostInfo.relays))
                    put("trace", traceJson())
                })
            }
            pendingSas?.let { o.put("remoteVerify", it) }
            val pairing = activePairingCode() != null
            o.put("pairing", pairing)
            if (pairing && pairingCode != null) {
                o.put("code", SyncCrypto.formatCode(pairingCode!!))
                o.put("expiresAt", pairingExpires)
            }
            o.put("port", server?.localPort ?: DEFAULT_PORT)
            o.put("addresses", JSONArray(LanSyncStore.localAddresses()))
        } catch (_: JSONException) {
        }
        return o.toString()
    }

    // ----------------------------------------------------------------- lifecycle

    @Synchronized
    fun onForeground() {
        foreground = true
        lastActiveAt = System.currentTimeMillis()
        (this as java.lang.Object).notifyAll()
        if (isPaired()) {
            ensureServer()
            discovery.startNsd()
            startRemote()
            if (remoteOn() && MeshCoordinator.get(ctx).communityRelays.enabled) {
                io.execute { mailbox.pollCommunityFallback() }
            }
        }
        if (mailbox.letterMissed) mailbox.redeliverAllMissed()
    }

    @Synchronized
    fun onBackground() {
        foreground = false
        lastActiveAt = System.currentTimeMillis()
        pairingCode = null
        if (background && isPaired()) {
            discovery.trimDiscoveryLater()
            return
        }
        if (activeInvite() != null || joining != null) return
        discovery.stopNsd()
        stopServer()
        stopRemote()
    }

    @Synchronized
    fun setBackgroundListening(on: Boolean) {
        background = on
        if (on && isPaired()) {
            ensureServer()
            discovery.startNsd()
            startRemote()
        } else if (!on && !foreground && activePairingCode() == null) {
            discovery.stopNsd()
            stopServer()
            stopRemote()
        }
    }

    fun isListening(): Boolean = server?.let { !it.isClosed } == true

    fun shutdown() {
        onBackground()
        io.shutdownNow()
        handlers.shutdownNow()
        publicHandlers.shutdownNow()
        mailbox.shutdown()
    }

    // ----------------------------------------------------------------- local pairing

    @Synchronized
    fun startPairing(infoJson: String?): String {
        val r = JSONObject()
        try {
            if (LanSyncStore.parsePeer(infoJson) == null) {
                r.put("error", "Invalid device info.")
                return r.toString()
            }
            if (peers().size >= MAX_PEERS) {
                r.put("error", "You're paired with $MAX_PEERS partners, the most this app allows. Unlink one first.")
                return r.toString()
            }
            val addrs = LanSyncStore.localAddresses()
            if (addrs.isEmpty()) {
                r.put("error", "Connect to Wi-Fi first.")
                return r.toString()
            }
            myInfoJson = infoJson ?: "{}"
            pairingCode = SyncCrypto.newPairingCode(random)
            pairingExpires = System.currentTimeMillis() + PAIRING_TTL_MS
            pairingFailures = 0
            if (!ensureServer()) {
                pairingCode = null
                r.put("error", "Couldn't open a local connection.")
                return r.toString()
            }
            r.put("code", SyncCrypto.formatCode(pairingCode!!))
            r.put("port", server!!.localPort)
            r.put("addresses", JSONArray(addrs))
            r.put("expiresAt", pairingExpires)
        } catch (_: JSONException) {
        }
        return r.toString()
    }

    @Synchronized
    fun cancelPairing() {
        pairingCode = null
        if (!isPaired()) stopServer()
    }

    private fun activePairingCode(): String? {
        val c = pairingCode ?: return null
        if (System.currentTimeMillis() > pairingExpires || pairingFailures >= MAX_PAIRING_FAILURES) {
            pairingCode = null
            return null
        }
        return c
    }

    fun joinPairing(host: String?, port: Int, rawCode: String?, infoJson: String?) {
        val code = SyncCrypto.normalizeCode(rawCode)
        val addr = parseAllowedHost(host)
        if (code == null || addr == null || port !in 1024..65535 || LanSyncStore.parsePeer(infoJson) == null) {
            emit(
                "pairResult",
                "ok",
                false,
                "error",
                if (code == null) "That code doesn't look right."
                else "Use the address shown on your partner's phone (for example 192.168.1.20)."
            )
            return
        }
        io.execute {
            try {
                connect(addr, port).use { s ->
                    val res = SyncProtocol.pair(
                        s.getInputStream(),
                        s.getOutputStream(),
                        code,
                        withRelays(infoJson ?: "{}"),
                        random,
                        SyncCrypto.PBKDF2_ITERATIONS
                    )
                    val peer = LanSyncStore.parsePeer(res.hostInfoJson) ?: throw IOException("bad peer info")
                    synchronized(this@LanSync) {
                        if (!roomFor(peer.optString("deviceId"))) throw IOException("too many partners")
                        storePairing(res.key, peer, addr.hostAddress ?: "", port)
                        myInfoJson = infoJson ?: "{}"
                        if (foreground || background) {
                            ensureServer()
                            discovery.startNsd()
                        }
                    }
                    SyncCrypto.wipe(res.key)
                    adoptRelays(relaysIn(res.hostInfoJson), peer.optString("name"))
                    listener.onSyncEvent("pairResult", JSONObject().apply {
                        put("ok", true)
                        put("initiator", true)
                        put("peer", peer)
                    })
                }
            } catch (e: Exception) {
                Log.w(TAG, "pairing failed: ${e.javaClass.simpleName}")
                emit(
                    "pairResult",
                    "ok",
                    false,
                    "error",
                    if (e is SocketTimeoutException || e is java.net.ConnectException) {
                        "Couldn't reach that phone. Check the address and that both phones are on the same Wi-Fi."
                    } else {
                        "Pairing didn't work. Check the code (it works once and expires after 10 minutes)."
                    }
                )
            }
        }
    }

    // ----------------------------------------------------------------- sync & media

    @Synchronized
    fun setPeerAddress(peer: String, host: String?, port: Int) {
        if (!isPeer(peer) || parseAllowedHost(host) == null || port !in 1024..65535) return
        peerPrefs(peer).edit().putString("peerHost", host).putInt("peerPort", port).apply()
    }

    fun syncNow(peer: String, payloadJson: String?): Boolean {
        val key: ByteArray?
        val addr: InetAddress?
        val port: Int
        val remote: Boolean
        synchronized(this) {
            if (!isPeer(peer)) return false
            key = loadKey(peer)
            val p = peerPrefs(peer)
            addr = parseAllowedHost(p.getString("peerHost", ""))
            port = p.getInt("peerPort", DEFAULT_PORT)
            remote = remoteOn()
        }
        if (key == null || (addr == null && !remote) || payloadJson == null || payloadJson.length > SyncProtocol.MAX_FRAME / 2) {
            SyncCrypto.wipe(key)
            return false
        }
        io.execute {
            var r: Route? = null
            try {
                mailbox.learnMyId(peer, payloadJson)
                val lanMs = if (remote && lettersAllowed() && mailbox.covered(peer)) LAN_QUICK_MS else LAN_CONNECT_MS
                r = if (forcedPunch()) null else openRoute(peer, addr, port, key, false, TIMEOUT_MS, lanMs)
                if (r == null && remote && lettersAllowed() && mailbox.syncByLetter(peer, payloadJson)) return@execute
                if (r == null && remote && !forcedPunch()) r = openDirect(peer, key, TIMEOUT_MS)
                if (r == null && remote && lettersAllowed() && mailbox.syncByCommunityFallback(peer, payloadJson)) return@execute
                if (r == null) {
                    val w = Work(peer).apply { payload = payloadJson }
                    if (remote && queueForWindow(w)) {
                        emit("syncWaiting", "peer", peer, "waiting", "1")
                        return@execute
                    }
                    throw IOException("partner not reachable")
                }
                if (!r.session) {
                    val reply = SyncProtocol.sync(r.pipe.input(), r.pipe.out(), key, payloadJson, random)
                    syncSucceeded(peer, "wifi", reply)
                    r.close()
                    if (remote && addr != null) shareAddressesOverLan(peer, addr, port, key)
                } else {
                    val w = Work(peer).apply { payload = payloadJson }
                    runClient(r, key, w)
                }
            } catch (e: Exception) {
                Log.w(TAG, "sync failed: ${e.javaClass.simpleName}" + if (BuildConfig.DEBUG) " ${e.message}" else "")
                emitFail(
                    peer,
                    "syncResult",
                    if (remote) remoteFailure(peer)
                    else "Couldn't reach your partner. Both phones need the app open on the same Wi-Fi."
                )
            } finally {
                r?.close()
                SyncCrypto.wipe(key)
            }
        }
        return true
    }

    @Throws(JSONException::class)
    private fun syncSucceeded(peer: String, via: String, reply: String) {
        peerPrefs(peer).edit().putLong("lastSync", System.currentTimeMillis()).apply()
        lastActiveAt = System.currentTimeMillis()
        lastRoutes[peer] = via
        listener.onSyncEvent("syncResult", JSONObject().apply {
            put("ok", true)
            put("payload", reply)
            put("peer", peer)
        })
    }

    fun fetchMedia(peer: String, wanted: List<String>): Boolean {
        val files = proofFiles(ctx)
        val ids = ArrayList<String>()
        for (id in wanted) {
            if (ProofFiles.validId(id) && !files.has(id) && !ids.contains(id) && ids.size < 30) ids.add(id)
        }
        if (ids.isEmpty()) return false
        val key: ByteArray?
        val addr: InetAddress?
        val port: Int
        val remote: Boolean
        synchronized(this) {
            if (!isPeer(peer)) return false
            key = loadKey(peer)
            val p = peerPrefs(peer)
            addr = parseAllowedHost(p.getString("peerHost", ""))
            port = p.getInt("peerPort", DEFAULT_PORT)
            remote = remoteOn()
        }
        if (key == null || (addr == null && !remote)) {
            SyncCrypto.wipe(key)
            return false
        }
        io.execute {
            var got = JSONArray()
            var missing = JSONArray()
            var reached = false
            try {
                if (addr != null && !remoteTestMode) {
                    for (id in ids) {
                        if (files.has(id)) {
                            got.put(id)
                            continue
                        }
                        try {
                            connect(addr, port, MEDIA_TIMEOUT_MS).use { s ->
                                val data = SyncProtocol.fetchMedia(s.getInputStream(), s.getOutputStream(), key, id, random)
                                reached = true
                                if (data != null && ProofFiles.looksRight(id, data)) {
                                    files.write(id, data)
                                    got.put(id)
                                } else {
                                    missing.put(id)
                                }
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "media fetch failed: ${e.javaClass.simpleName}")
                            missing.put(id)
                            if (!reached) break
                        }
                    }
                }
                if (!reached && remote) {
                    val r = if (forcedPunch()) null else openDirect(peer, key, TIMEOUT_MS)
                    if (r != null) {
                        got = JSONArray()
                        missing = JSONArray()
                        try {
                            reached = fetchOverSession(r, key, ids, got, missing)
                        } finally {
                            r.close()
                        }
                    } else {
                        val w = Work(peer).apply { media.addAll(ids) }
                        if (queueForWindow(w)) return@execute
                    }
                }
            } finally {
                SyncCrypto.wipe(key)
            }
            try {
                listener.onSyncEvent("mediaReady", JSONObject().apply {
                    put("ok", reached)
                    put("got", got)
                    put("missing", missing)
                    put("peer", peer)
                })
            } catch (_: JSONException) {
            }
        }
        return true
    }

    @Synchronized
    fun unpair(peer: String) {
        val ids = peers().toMutableList()
        if (!ids.remove(peer)) return
        peerPrefs(peer).edit().clear().commit()
        LanSyncStore.setPeers(ctx, ids)
        lastRoutes.remove(peer)
        lastSentInfo.remove(peer)
        lastSentInfoAt.remove(peer)
        val w = synchronized(remoteLock) { pending.remove(peer) }
        if (w != null) giveUp(w, "Unlinked.")
        mailbox.sentHash.remove(peer)
        mailbox.heardHash.remove(peer)
        mailbox.updateLines()
        discovery.stopNsd()
        if (ids.isNotEmpty()) {
            if (server != null) discovery.startNsd()
            return
        }
        stopRemote()
        val relays = prefs().getString("relays", "") ?: ""
        prefs().edit().clear().putString("relays", relays).apply()
        LanSyncStore.deleteWrappingKey()
        if (activePairingCode() == null) stopServer()
    }

    // ----------------------------------------------------------------- server

    @Synchronized
    private fun ensureServer(): Boolean {
        if (server != null && !server!!.isClosed) return true
        return try {
            var ss = ServerSocket()
            ss.reuseAddress = true
            try {
                ss.bind(InetSocketAddress(DEFAULT_PORT))
            } catch (_: IOException) {
                ss.close()
                ss = ServerSocket()
                ss.bind(InetSocketAddress(0))
            }
            server = ss
            val accepting = ss
            serverThread = Thread({ acceptLoop(accepting) }, "pup-sync-server").apply {
                isDaemon = true
                start()
            }
            true
        } catch (_: IOException) {
            server = null
            false
        }
    }

    @Synchronized
    private fun stopServer() {
        try {
            server?.close()
        } catch (_: IOException) {
        }
        server = null
        serverThread = null
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed) {
            val s = try {
                ss.accept()
            } catch (_: IOException) {
                break
            }
            val remote = s.inetAddress
            if (isAllowedPeer(remote)) {
                handlers.execute { handle(s) }
                continue
            }
            if ((!remoteOn() && (activeInvite() == null || discovery.inviteNearby)) || !admitPublic()) {
                closeQuietly(s)
                continue
            }
            try {
                publicHandlers.execute { handlePublic(s) }
            } catch (_: RuntimeException) {
                publicActive.decrementAndGet()
                closeQuietly(s)
            }
        }
    }

    private fun handle(s: Socket) {
        val remoteHost = s.inetAddress?.hostAddress ?: ""
        try {
            s.soTimeout = TIMEOUT_MS
            val host = PartnerHost(remoteHost, true)
            val knocked = SyncProtocol.serve(s.getInputStream(), s.getOutputStream(), host, random, SyncCrypto.PBKDF2_ITERATIONS)
            if (knocked && host.inviteKnock != null) {
                hostInvite(s, host.inviteKnock!!, remoteHost)
                return
            }
            val peerId = host.peer
            val k = host.knock
            if (knocked && k != null && peerId != null) {
                val key = synchronized(this) { loadKey(peerId) } ?: return
                try {
                    if (RemoteLink.serveSession(s.getInputStream(), s.getOutputStream(), key, k.nonce, host, random, SyncCrypto.PBKDF2_ITERATIONS) > 0) {
                        lastRoutes[peerId] = "internet"
                    }
                } finally {
                    SyncCrypto.wipe(key)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "incoming connection rejected: ${e.javaClass.simpleName}")
        } finally {
            closeQuietly(s)
        }
    }

    private inner class PartnerHost : SyncProtocol.Host {
        private val remoteHost: String
        private val lan: Boolean
        var knock: RemoteLink.Knock? = null
        var inviteKnock: RemoteLink.Knock? = null
        private val ids: List<String>
        @Volatile
        var peer: String? = null

        constructor(remoteHost: String, lan: Boolean) {
            this.remoteHost = remoteHost
            this.lan = lan
            this.ids = peers()
        }

        constructor(remoteHost: String, peer: String) : this(remoteHost, false) {
            this.peer = peer
        }

        override fun pairingCode(): String? = if (lan && knock == null) activePairingCode() else null
        override fun sharedKey(): ByteArray? {
            val p = peer ?: return null
            return synchronized(this@LanSync) { loadKey(p) }
        }
        override fun sharedKeys(): Array<ByteArray?> {
            if (peer != null) {
                val k = sharedKey()
                return if (k == null) emptyArray() else arrayOf(k)
            }
            val out = arrayOfNulls<ByteArray>(ids.size)
            synchronized(this@LanSync) {
                for (i in ids.indices) out[i] = loadKey(ids[i])
            }
            return out
        }
        override fun usePeer(index: Int) {
            if (peer == null && index in ids.indices) peer = ids[index]
        }
        override fun onPairingFailure() {
            if (!lan) return
            if (++pairingFailures >= MAX_PAIRING_FAILURES) {
                pairingCode = null
                emit("pairResult", "ok", false, "error", "Too many wrong codes. Start pairing again for a new code.")
            }
        }
        override fun onPaired(key: ByteArray, clientInfoJson: String): String {
            if (!lan || knock != null) throw IOException("not pairing")
            val peerObj = LanSyncStore.parsePeer(clientInfoJson) ?: throw IOException("bad peer info")
            val info: String
            synchronized(this@LanSync) {
                if (!roomFor(peerObj.optString("deviceId"))) throw IOException("too many partners")
                storePairing(key, peerObj, remoteHost, DEFAULT_PORT)
                pairingCode = null
                info = withRelays(myInfoJson)
                if (foreground || background) discovery.startNsd()
            }
            SyncCrypto.wipe(key)
            adoptRelays(relaysIn(clientInfoJson), peerObj.optString("name"))
            listener.onSyncEvent("pairResult", JSONObject().apply {
                put("ok", true)
                put("initiator", false)
                put("peer", peerObj)
            })
            return info
        }
        override fun onSync(payloadJson: String): String {
            val p = peer ?: throw IOException("unknown partner")
            val reply = synchronized(mergeLock) { listener.mergeFromPartner(p, payloadJson) }
            val e = peerPrefs(p).edit().putLong("lastSync", System.currentTimeMillis())
            lastActiveAt = System.currentTimeMillis()
            if (lan && knock == null) {
                e.putString("peerHost", remoteHost)
                lastRoutes[p] = "wifi"
            }
            e.apply()
            return reply
        }
        override fun onMedia(id: String): ByteArray? = proofFiles(ctx).read(id)
        override fun onKnock(frame: ByteArray): Boolean {
            if (!lan || knock != null || !remoteOn()) return false
            val who = arrayOfNulls<String>(1)
            val k = knockFromAnyPartner(frame, who) ?: return false
            knock = k
            peer = who[0]
            return true
        }
        override fun onInviteKnock(frame: ByteArray): Boolean {
            if (!lan || knock != null || inviteKnock != null) return false
            inviteKnock = checkInviteKnock(frame)
            return inviteKnock != null
        }
        override fun onAddresses(info: String): String {
            val p = peer
            if (!remoteOn() || p == null) return ""
            storePeerInfo(p, info, false)
            val mine = RemoteLink.format(myInfo())
            markInfoSent(p)
            return mine
        }
    }

    private fun knockFromAnyPartner(frame: ByteArray, who: Array<String?>): RemoteLink.Knock? {
        for (id in peers()) {
            val key = synchronized(this) { loadKey(id) } ?: continue
            try {
                val k = RemoteLink.verifyKnock(key, frame) ?: continue
                if (RemoteLink.isOwn(k.nonce) || !replay.add(k.nonce)) return null
                who[0] = id
                return k
            } finally {
                SyncCrypto.wipe(key)
            }
        }
        return null
    }

    private fun roomFor(id: String): Boolean {
        val ids = peers()
        return ids.contains(id) || ids.size < MAX_PEERS
    }

    // ----------------------------------------------------------------- internet sync

    fun remoteOn(): Boolean = prefs().getBoolean("remoteOn", true)

    @Synchronized
    fun setRemoteSync(on: Boolean) {
        prefs().edit().putBoolean("remoteOn", on).apply()
        lastSentInfo.clear()
        if (on) {
            if (isListening()) startRemote()
        } else {
            stopRemote()
        }
    }

    fun setRemoteTestMode(on: Boolean) {
        remoteTestMode = allowLoopback && on
        lastSentInfo.clear()
    }

    @Synchronized
    fun setMyEndpoint(text: String?): String {
        val v = text?.trim() ?: ""
        if (v.isNotEmpty() && RemoteLink.parseEndpoint(v, DEFAULT_PORT) == null) {
            return "Use an address like 203.0.113.5:47391, [2001:db8::5]:47391 or home.example.net:47391."
        }
        prefs().edit().putString("myEndpoint", v).apply()
        lastSentInfo.clear()
        return ""
    }

    fun connectionCode(peer: String): String {
        val key = synchronized(this) { if (isPeer(peer)) loadKey(peer) else null }
        if (key == null || !remoteOn()) {
            SyncCrypto.wipe(key)
            return ""
        }
        return try {
            RemoteLink.encodeCode(key, RemoteLink.format(myInfo()), random)
        } catch (_: Exception) {
            ""
        } finally {
            SyncCrypto.wipe(key)
        }
    }

    fun useConnectionCode(text: String?): String {
        val r = JSONObject()
        try {
            val who = arrayOfNulls<String>(1)
            val err = applyConnectionCode(text, who)
            if (err.isEmpty()) r.put("peer", who[0]) else r.put("error", err)
        } catch (_: JSONException) {
        }
        return r.toString()
    }

    private fun applyConnectionCode(text: String?, who: Array<String?>): String {
        val ids = peers()
        if (ids.isEmpty()) return "Pair first."
        var info: String? = null
        for (id in ids) {
            val key = synchronized(this) { loadKey(id) } ?: continue
            try {
                info = RemoteLink.decodeCode(key, text)
            } finally {
                SyncCrypto.wipe(key)
            }
            if (info != null) {
                who[0] = id
                break
            }
        }
        if (info == null) return "That isn't a connection code from one of your partners' phones."
        val i = RemoteLink.parse(info, remoteTestMode) ?: return "That code couldn't be read. Ask for a new one."
        if (i.at < System.currentTimeMillis() - CODE_MAX_AGE_MS) return "That code is more than a week old. Ask for a new one."
        if (i.samePlaces(myInfo())) return "That's this phone's own code. Paste the one from your partner's phone."
        if (i.isEmpty()) return "Your partner's phone has no internet address right now. Ask them to try again on another network, or set a public address."
        storePeerInfo(who[0]!!, info, true)
        return ""
    }

    fun testRemote(peer: String): Boolean {
        val key = synchronized(this) { if (isPeer(peer)) loadKey(peer) else null }
        if (key == null || !remoteOn()) {
            SyncCrypto.wipe(key)
            return false
        }
        io.execute {
            var r: Route? = null
            try {
                val viaLine = if (lettersAllowed()) mailbox.testByLetter(peer) else null
                if (viaLine == true) {
                    lastRoutes[peer] = "relay"
                    emit("remoteTest", "peer", peer, "ok", "true", "via", "line")
                    return@execute
                }
                r = if (forcedPunch()) null else openDirect(peer, key, TIMEOUT_MS)
                val w = Work(peer).apply { test = true }
                if (r != null) {
                    runClient(r, key, w)
                    return@execute
                }
                if (lettersAllowed() && mailbox.testByCommunityFallback(peer)) {
                    lastRoutes[peer] = "community"
                    emit("remoteTest", "peer", peer, "ok", "true", "via", "community")
                    return@execute
                }
                if (queueForWindow(w)) {
                    emit("remoteTest", "peer", peer, "waiting", "1")
                    return@execute
                }
                emitFail(peer, "remoteTest", remoteHint(peer))
            } catch (_: Exception) {
                emitFail(peer, "remoteTest", remoteHint(peer))
            } finally {
                r?.close()
                SyncCrypto.wipe(key)
            }
        }
        return true
    }

    @Throws(JSONException::class)
    private fun remoteStatus(): JSONObject = JSONObject().apply {
        val p = prefs()
        put("on", remoteOn())
        put("test", remoteTestMode)
        put("endpoint", p.getString("myEndpoint", ""))
        put("relays", JSONArray(myRelays()))
        put("relayState", relayState)
        put("lines", mailbox.lineStatus())
        put("mine", JSONArray(myAddresses()))
        put("background", background)
        put("exactAlarms", canUseExactAlarms())
    }

    @Throws(JSONException::class)
    private fun peerRemoteStatus(id: String): JSONObject = JSONObject().apply {
        val peer = peerInfo(id)
        put("peerAddrs", JSONArray(peer?.addrs ?: emptyList<String>()))
        put("peerEndpoint", peer?.endpoint ?: "")
        put("peerRelays", JSONArray(peer?.relays ?: emptyList<String>()))
        put("peerInfoAt", peer?.at ?: 0)
        put("lastRoute", lastRoutes[id] ?: "")
        synchronized(remoteLock) { put("waiting", pending.containsKey(id)) }
        put("addressChanged", partnerLostUs(id))
        put("line", when {
            mailbox.partnerOnLine(id) -> "online"
            mailbox.covered(id) -> "mailbox"
            else -> ""
        })
        put("lineReady", mailbox.myIdFor(id).isNotEmpty())
    }

    internal fun myInfo(): RemoteLink.Info = RemoteLink.Info().apply {
        val s = server
        port = if (s != null && !s.isClosed) s.localPort else DEFAULT_PORT
        addrs.addAll(myAddresses())
        udpPort = UdpLink.PORT
        endpoint = prefs().getString("myEndpoint", "") ?: ""
        relays.addAll(myRelays())
        at = System.currentTimeMillis()
    }

    private fun placesKey(i: RemoteLink.Info): String {
        val c = RemoteLink.Info().apply {
            port = i.port
            punchPort = i.punchPort
            udpPort = i.udpPort
            addrs.addAll(i.addrs)
            relays.addAll(i.relays)
            endpoint = i.endpoint
            at = 0
        }
        return RemoteLink.format(c)
    }

    private fun myAddresses(): List<String> = LanSyncStore.internetAddresses(remoteTestMode, LanSyncStore.addressFlags(ctx))
    private fun peerInfo(peer: String): RemoteLink.Info? = RemoteLink.parse(peerPrefs(peer).getString("peerInfo", null), remoteTestMode)

    private fun storePeerInfo(peer: String, text: String?, force: Boolean) {
        val i = RemoteLink.parse(text, remoteTestMode) ?: return
        if (i.samePlaces(myInfo())) return
        if (isPeer(peer)) adoptRelays(i.relays, peerPrefs(peer).getString("peerName", ""))
        synchronized(this) {
            if (!isPeer(peer)) return
            val old = peerInfo(peer)
            if (!force && old != null && i.at < old.at) return
            peerPrefs(peer).edit().putString("peerInfo", text).apply()
            if (old == null || old.relays != i.relays) mailbox.updateLines()
        }
    }

    private fun markInfoSent(peer: String) {
        val mine = myInfo()
        lastSentInfo[peer] = placesKey(mine)
        lastSentInfoAt[peer] = System.currentTimeMillis()
        rememberKnown(peer, mine)
    }

    private fun rememberKnown(peer: String, mine: RemoteLink.Info) {
        if (mine.addrs.isEmpty() || !isPeer(peer)) return
        peerPrefs(peer).edit().putString("knownByPartner", TextUtils.join(",", mine.addrs)).apply()
    }

    private fun partnerLostUs(peer: String): Boolean {
        if (!remoteOn() || !(prefs().getString("myEndpoint", "") ?: "").isEmpty()) return false
        val known = peerPrefs(peer).getString("knownByPartner", "") ?: ""
        if (known.isEmpty()) return false
        val now = myAddresses()
        if (now.isEmpty()) return false
        for (h in known.split(',')) if (now.contains(h)) return false
        return true
    }

    private fun needInfoSend(peer: String): Boolean {
        val at = lastSentInfoAt[peer]
        return placesKey(myInfo()) != lastSentInfo[peer] || at == null || System.currentTimeMillis() - at > ADDR_RESEND_MS
    }

    private fun openRoute(peer: String, lanAddr: InetAddress?, lanPort: Int, key: ByteArray, remote: Boolean, readTimeoutMs: Int, lanConnectMs: Int): Route? {
        if (lanAddr != null && !remoteTestMode) {
            try {
                return Route(connect(lanAddr, lanPort, readTimeoutMs, lanConnectMs), false, "wifi")
            } catch (_: IOException) {
            }
        }
        return if (remote) openDirect(peer, key, readTimeoutMs) else null
    }

    private fun openDirect(peer: String, key: ByteArray, readTimeoutMs: Int, connectMs: Int = REMOTE_CONNECT_MS, maxTargets: Int = 6): Route? {
        val all = directTargets(peerInfo(peer))
        val targets = all.subList(0, minOf(maxTargets, all.size))
        val s = RemoteLink.connectFirst(targets, connectMs) { c ->
            try {
                c.soTimeout = readTimeoutMs
                RemoteLink.openSession(c.getInputStream(), c.getOutputStream(), key, random)
                true
            } catch (_: Exception) {
                false
            }
        } ?: return null
        return Route(s, true, if (s.inetAddress is Inet6Address) "ipv6" else "internet")
    }

    private fun directTargets(peer: RemoteLink.Info?): List<InetSocketAddress> {
        val out = ArrayList<InetSocketAddress>()
        if (peer == null) return out
        val mine = myAddresses()
        if (peer.endpoint.isNotEmpty() && peer.endpoint != prefs().getString("myEndpoint", "")) {
            val hp = RemoteLink.parseEndpoint(peer.endpoint, peer.port)
            if (hp != null) {
                try {
                    for (a in InetAddress.getAllByName(hp[0])) {
                        if (out.size < 2 && !a.isLoopbackAddress && !a.isAnyLocalAddress && !a.isMulticastAddress) {
                            out.add(InetSocketAddress(a, hp[1].toInt()))
                        }
                    }
                } catch (_: IOException) {
                }
            }
        }
        for (h in peer.addrs) {
            val a = RemoteLink.literal(h)
            if (a != null && out.size < 6 && !mine.contains(a.hostAddress)) out.add(InetSocketAddress(a, peer.port))
        }
        return out
    }

    @Throws(Exception::class)
    private fun runClient(r: Route, key: ByteArray, w: Work) {
        val input = r.pipe.input()
        val out = r.pipe.out()
        val pl = w.payload
        if (pl != null) {
            val reply = SyncProtocol.sync(input, out, key, pl, random)
            w.payload = null
            syncSucceeded(w.peer, r.via, reply)
        }
        if (w.media.isNotEmpty()) {
            val got = JSONArray()
            val missing = JSONArray()
            val reached = fetchOverSession(r, key, w.media, got, missing)
            w.media.clear()
            listener.onSyncEvent("mediaReady", JSONObject().apply {
                put("ok", reached)
                put("got", got)
                put("missing", missing)
                put("peer", w.peer)
            })
        }
        try {
            val theirs = SyncProtocol.exchangeAddresses(input, out, key, RemoteLink.format(myInfo()), random)
            storePeerInfo(w.peer, theirs, false)
            markInfoSent(w.peer)
        } catch (e: Exception) {
            if (w.test) throw e
        }
        if (w.test) {
            w.test = false
            lastRoutes[w.peer] = r.via
            emit("remoteTest", "peer", w.peer, "ok", "true", "via", r.via)
        }
    }

    private fun fetchOverSession(r: Route, key: ByteArray, ids: List<String>, got: JSONArray, missing: JSONArray): Boolean {
        val files = proofFiles(ctx)
        var reached = false
        for (id in ids) {
            if (files.has(id)) {
                got.put(id)
                continue
            }
            try {
                val data = SyncProtocol.fetchMedia(r.pipe.input(), r.pipe.out(), key, id, random)
                reached = true
                if (data != null && ProofFiles.looksRight(id, data)) {
                    files.write(id, data)
                    got.put(id)
                } else {
                    missing.put(id)
                }
            } catch (_: Exception) {
                missing.put(id)
                break
            }
        }
        return reached
    }

    private fun shareAddressesOverLan(peer: String, addr: InetAddress, port: Int, key: ByteArray) {
        if (!needInfoSend(peer)) return
        try {
            connect(addr, port, MEDIA_TIMEOUT_MS).use { s ->
                val theirs = SyncProtocol.exchangeAddresses(s.getInputStream(), s.getOutputStream(), key, RemoteLink.format(myInfo()), random)
                storePeerInfo(peer, theirs, false)
                markInfoSent(peer)
            }
        } catch (e: Exception) {
            Log.w(TAG, "address exchange skipped: ${e.javaClass.simpleName}")
        }
    }

    private fun queueForWindow(w: Work): Boolean {
        if (!canPunch(w.peer)) return false
        synchronized(remoteLock) {
            val p = pending[w.peer]
            if (p == null) {
                pending[w.peer] = w
            } else {
                if (w.payload != null) p.payload = w.payload
                for (id in w.media) if (!p.media.contains(id)) p.media.add(id)
                p.test = p.test or w.test
                p.since = maxOf(p.since, w.since)
            }
        }
        if (mailbox.partnerOnLine(w.peer)) mailbox.ringAsync(w.peer)
        return true
    }

    private fun canPunch(peer: String): Boolean {
        val t = synchronized(this) { punchThread }
        val i = peerInfo(peer)
        return t != null && t.isAlive && (punchPairs(i).isNotEmpty() || relaysFor(i).isNotEmpty() || mailbox.covered(peer))
    }

    private fun retryLater(w: Work) {
        if (System.currentTimeMillis() - w.since < PENDING_MS && remoteOn() && isPeer(w.peer) && queueForWindow(w)) return
        giveUp(w, remoteFailure(w.peer))
    }

    private fun giveUp(w: Work, why: String) {
        if (w.payload != null) emitFail(w.peer, "syncResult", why)
        if (w.media.isNotEmpty()) {
            try {
                listener.onSyncEvent("mediaReady", JSONObject().apply {
                    put("ok", false)
                    put("got", JSONArray())
                    put("missing", JSONArray(w.media))
                    put("peer", w.peer)
                })
            } catch (_: JSONException) {
            }
        }
        if (w.test) emitFail(w.peer, "remoteTest", remoteHint(w.peer))
    }

    private fun failPending(why: String) {
        val ws = synchronized(remoteLock) { ArrayList(pending.values).also { pending.clear() } }
        for (w in ws) giveUp(w, why)
    }

    @Synchronized
    private fun startRemote() {
        if (!remoteOn() || !isPaired() || server == null || server!!.isClosed) return
        if (punchThread == null || !punchThread!!.isAlive) {
            punchThread = Thread({ punchLoop() }, "pup-sync-punch").apply { isDaemon = true; start() }
        }
        registerNetworkCallback()
        mailbox.updateLines()
    }

    @Synchronized
    private fun stopRemote() {
        punchThread?.interrupt()
        punchThread = null
        cancelWake()
        unregisterNetworkCallback()
        mailbox.closeLines()
        try {
            handlers.execute { failPending("Internet sync stopped.") }
        } catch (_: RuntimeException) {
        }
    }

    private fun punchLoop() {
        val me = Thread.currentThread()
        while (!me.isInterrupted) {
            var target = nextSlot(System.currentTimeMillis())
            while (true) {
                val now = System.currentTimeMillis()
                synchronized(this) {
                    if (punchThread !== me) return
                    val t = nextSlot(now)
                    if (t < target) target = t
                    if (foreground) cancelWake() else if (wakeScheduledFor != target) scheduleWake(target)
                    if (now >= target) break
                    try {
                        (this as java.lang.Object).wait(minOf(1000L, target - now))
                    } catch (_: InterruptedException) {
                        return
                    }
                }
            }
            if (System.currentTimeMillis() - target > 3000) continue
            if (BuildConfig.DEBUG) {
                Log.d(TAG, "slot $target" + (if (foreground) " (in front)" else " (background)") + " late ${System.currentTimeMillis() - target} ms")
            }
            try {
                runWindow(target + WINDOW_OPEN_MS)
            } catch (e: RuntimeException) {
                Log.w(TAG, "punch window failed: ${e.javaClass.simpleName}")
            }
            val after = System.currentTimeMillis()
            try {
                if (after < target + WINDOW_OPEN_MS) Thread.sleep(target + WINDOW_OPEN_MS - after)
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    fun nextSlot(now: Long): Long {
        val waiting = synchronized(remoteLock) { pending.isNotEmpty() }
        var every = slotEvery(foreground, waiting, now - lastActiveAt)
        if (!waiting && mailbox.allCovered()) every = LanSyncMailbox.LINE_CHECK_MS
        var start = now - now % every
        if (now - start > 1500) start += every
        return start
    }

    private fun canUseExactAlarms(): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        return am.canScheduleExactAlarms()
    }

    private fun wakeIntent(slot: Long, flags: Int): PendingIntent {
        val i = Intent(ACTION_PUNCH_WAKE)
            .setClassName(ctx, "com.puptracker.app.system.PunchWakeReceiver")
            .putExtra("slot", slot)
        return PendingIntent.getBroadcast(ctx, 7300, i, PendingIntent.FLAG_IMMUTABLE or flags)
    }

    private fun scheduleWake(slot: Long) {
        wakeScheduledFor = slot
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = wakeIntent(slot, PendingIntent.FLAG_UPDATE_CURRENT)
        try {
            if (canUseExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, slot - 1500, pi)
                return
            }
        } catch (_: SecurityException) {
        }
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, slot - 50_000, pi)
    }

    private fun cancelWake() {
        if (wakeScheduledFor == 0L) return
        wakeScheduledFor = 0L
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        val pi = wakeIntent(0, PendingIntent.FLAG_NO_CREATE)
        if (am != null && pi != null) {
            am.cancel(pi)
            pi.cancel()
        }
    }

    @Synchronized
    fun wakeHoldFor(slot: Long): Long {
        val t = punchThread
        if (t == null || !t.isAlive) return 0
        val now = System.currentTimeMillis()
        if (now > slot + 2000) return 0
        (this as java.lang.Object).notifyAll()
        val waiting = synchronized(remoteLock) { pending.isNotEmpty() }
        if (!waiting && mailbox.allCovered() && !mailbox.linesNeedKick(now)) {
            return maxOf(1000L, slot + 4000 - now)
        }
        return minOf(75_000L, slot + WINDOW_OPEN_MS + 3000 - now)
    }

    private fun runWindow(deadline: Long) {
        mailbox.kickLines(false)
        discovery.trimDiscovery()
        if (remoteOn() && MeshCoordinator.get(ctx).communityRelays.enabled) {
            mailbox.pollCommunityFallback()
        }
        val ids = peers()
        if (ids.size == 1) {
            runWindow(ids[0], deadline, false)
            return
        }
        val ts = ArrayList<Thread>()
        for (id in ids) {
            val t = Thread({
                try {
                    runWindow(id, deadline, false)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "punch window failed: ${e.javaClass.simpleName}")
                }
            }, "pup-sync-window").apply { isDaemon = true; start() }
            ts.add(t)
        }
        for (t in ts) {
            try {
                t.join(maxOf(1L, deadline - System.currentTimeMillis()) + 60_000)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            }
        }
    }

    private fun runWindow(peer: String, deadline: Long, summoned: Boolean) {
        if (!meeting.add(peer)) return
        try {
            runWindowOnce(peer, deadline, summoned)
        } finally {
            meeting.remove(peer)
        }
    }

    private fun runWindowOnce(peer: String, deadline: Long, summoned: Boolean) {
        val work = synchronized(remoteLock) { pending.remove(peer) }
        if (!summoned && mailbox.covered(peer)) {
            if (work != null && work.payload != null && lettersAllowed() && mailbox.syncByLetter(peer, work.payload!!)) {
                work.payload = null
            }
            if (work != null && !work.done()) {
                if (System.currentTimeMillis() - work.since < PENDING_MS && remoteOn()) queueForWindow(work)
                else giveUp(work, remoteFailure(peer))
            }
            return
        }
        val key = synchronized(this) { loadKey(peer) }
        var s: Pipe? = null
        try {
            if (key == null) return
            if (work != null && !forcedPunch()) {
                val r = openDirect(peer, key, TIMEOUT_MS, WINDOW_DIRECT_MS.toInt(), 2)
                if (r != null) {
                    try {
                        runClient(r, key, work)
                    } finally {
                        r.close()
                    }
                    return
                }
            } else if (work == null && !forcedPunch() && recentlyOnWifi(peer)) {
                return
            }
            val met = punchBoth(peerInfo(peer), key, deadline) ?: return
            s = met.pipe
            s.setReadTimeout(TIMEOUT_MS)
            val role = RemoteLink.negotiate(s.input(), s.out(), key, work != null, replay, random)
            if (BuildConfig.DEBUG) Log.d(TAG, "slot role $role over ${met.via}")
            if (role == RemoteLink.ROLE_CLIENT) {
                runClient(Route(s, true, met.via), key, work ?: Work(peer))
            } else if (role == RemoteLink.ROLE_HOST) {
                val n = RemoteLink.serveLoop(s.input(), s.out(), PartnerHost(s.remoteHost(), peer), random, SyncCrypto.PBKDF2_ITERATIONS)
                if (n > 0) {
                    lastRoutes[peer] = met.via
                    if (work != null && work.payload != null) {
                        work.payload = null
                        emit("syncResult", "peer", peer, "ok", "true", "served", "1")
                    }
                    if (work != null && work.test) {
                        work.test = false
                        emit("remoteTest", "peer", peer, "ok", "true", "via", met.via)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "punch session failed: ${e.javaClass.simpleName}")
        } finally {
            s?.close()
            SyncCrypto.wipe(key)
            if (work != null && !work.done()) {
                if (work.payload != null && remoteOn() && lettersAllowed() && mailbox.syncByCommunityFallback(peer, work.payload!!)) {
                    work.payload = null
                }
                if (!work.done()) retryLater(work)
            }
        }
    }

    private fun recentlyOnWifi(peer: String): Boolean =
        lastRoutes[peer] == "wifi" && System.currentTimeMillis() - peerPrefs(peer).getLong("lastSync", 0) < 2 * 60 * 1000

    private fun punchPairs(peer: RemoteLink.Info?): List<Array<InetSocketAddress>> {
        val out = ArrayList<Array<InetSocketAddress>>()
        if (peer == null) return out
        val mine = myAddresses()
        for (m in mine) {
            val a = RemoteLink.literal(m) ?: continue
            for (h in peer.addrs) {
                val b = RemoteLink.literal(h)
                if (b == null || a.javaClass != b.javaClass || mine.contains(b.hostAddress)) continue
                out.add(arrayOf(InetSocketAddress(a, RemoteLink.PUNCH_PORT), InetSocketAddress(b, peer.punchPort)))
                if (out.size >= 8) return out
            }
        }
        return out
    }

    private fun punchAny(pairs: List<Array<InetSocketAddress>>, deadline: Long, stop: AtomicBoolean): Socket? {
        val won = LinkedBlockingQueue<Socket>()
        val running = AtomicInteger(pairs.size)
        val threads = ArrayList<Thread>()
        for (p in pairs) {
            val t = Thread({
                val s = RemoteLink.punch(p[0].address, p[0].port, p[1].address, p[1].port, deadline, stop)
                if (s != null) won.add(s)
                running.decrementAndGet()
            }, "pup-sync-punch-try").apply { isDaemon = true; start() }
            threads.add(t)
        }
        var first: Socket? = null
        try {
            while (first == null) {
                val wait = deadline - System.currentTimeMillis()
                if (wait <= 0 || (running.get() == 0 && won.isEmpty())) break
                first = won.poll(minOf(wait, 300L), TimeUnit.MILLISECONDS)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        stop.set(true)
        for (t in threads) {
            try {
                t.join(4500)
            } catch (_: InterruptedException) {
                break
            }
        }
        while (true) {
            val extra = won.poll() ?: break
            closeQuietly(extra)
        }
        return first
    }

    private fun punchBoth(peer: RemoteLink.Info?, key: ByteArray, deadline: Long): Punched? {
        val pairs = if (punchMode == "udp" || punchMode == "relay") emptyList() else punchPairs(peer)
        val udpPort = UdpLink.portFor(key)
        val targets = if (punchMode == "tcp" || punchMode == "relay") emptyList() else udpTargets(peer, udpPort)
        val socks = if (targets.isEmpty()) emptyList() else udpSockets(targets, udpPort)
        val relays = if (punchMode == "udp" || punchMode == "tcp") emptyList() else relaysFor(peer)
        if (pairs.isEmpty() && socks.isEmpty() && relays.isEmpty()) return null
        val stops = arrayOf(AtomicBoolean(), AtomicBoolean(), AtomicBoolean())
        val won = LinkedBlockingQueue<Array<Any?>>()
        val decided = AtomicBoolean()
        val running = BooleanArray(3)
        val via = arrayOf("udp", "punch", "relay")
        val relayOutcome = RelayLink.Outcome()

        if (socks.isNotEmpty()) {
            val k = key.clone()
            running[0] = race(0, won, decided) {
                try {
                    UdpLink.punch(socks, targets, k, deadline, stops[0], random)
                } finally {
                    SyncCrypto.wipe(k)
                }
            }
        }
        if (pairs.isNotEmpty()) running[1] = race(1, won, decided) { punchAny(pairs, deadline, stops[1]) }
        if (relays.isNotEmpty()) {
            val token = try {
                RelayLink.token(key)
            } catch (_: GeneralSecurityException) {
                return null
            }
            running[2] = race(2, won, decided) { RelayLink.meetAny(relayTargets(relays), token, relayPhone, deadline, stops[2], relayOutcome) }
        }
        val best = arrayOfNulls<Any>(3)
        var graceUntil = 0L
        try {
            while (true) {
                val b = bestRank(best)
                if (b == 0) break
                val now = System.currentTimeMillis()
                var betterRunning = false
                for (r in 0 until if (b < 0) 3 else b) betterRunning = betterRunning or running[r]
                if (!betterRunning) break
                val wait = (if (b >= 0) graceUntil else deadline + 2000) - now
                if (wait <= 0) break
                val o = won.poll(wait, TimeUnit.MILLISECONDS) ?: continue
                val rank = o[0] as Int
                running[rank] = false
                if (o[1] != null) {
                    best[rank] = o[1]
                    if (graceUntil == 0L) graceUntil = System.currentTimeMillis() + UDP_GRACE_MS
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        for (st in stops) st.set(true)
        synchronized(won) {
            decided.set(true)
            while (true) {
                val o = won.poll() ?: break
                val rank = o[0] as Int
                val conn = o[1] ?: continue
                if (best[rank] == null) best[rank] = conn else closeConnection(conn)
            }
        }
        if (relays.isNotEmpty()) {
            relayState = if (relayOutcome.reached) (if (best[2] != null) "ok" else "alone") else "unreachable"
        }
        val b = bestRank(best)
        for (r in 0 until 3) if (r != b && best[r] != null) closeConnection(best[r]!!)
        if (b < 0) return null
        if (BuildConfig.DEBUG) Log.d(TAG, "met over ${via[b]}")
        val pipe = if (best[b] is UdpLink.Conn) Pipe.of(best[b] as UdpLink.Conn) else Pipe.of(best[b] as Socket)
        return Punched(pipe, via[b])
    }

    private fun race(rank: Int, won: LinkedBlockingQueue<Array<Any?>>, decided: AtomicBoolean, attempt: Callable<Any?>): Boolean {
        Thread({
            var c: Any? = null
            try {
                c = attempt.call()
            } catch (_: Exception) {
            }
            synchronized(won) {
                if (!decided.get()) {
                    won.add(arrayOf(rank, c))
                    return@Thread
                }
            }
            if (c != null) closeConnection(c)
        }, "pup-sync-meet-$rank").apply { isDaemon = true; start() }
        return true
    }

    private fun bestRank(best: Array<Any?>): Int {
        for (r in best.indices) if (best[r] != null) return r
        return -1
    }

    private fun closeConnection(c: Any) {
        when (c) {
            is UdpLink.Conn -> c.close()
            is Socket -> closeQuietly(c)
        }
    }

    // ----------------------------------------------------------------- relays

    private fun myRelays(): List<String> {
        val out = ArrayList<String>()
        for (r in (prefs().getString("relays", "") ?: "").split('\n')) {
            val a = RemoteLink.relayAddress(r)
            if (a != null && !out.contains(a) && out.size < RemoteLink.MAX_RELAYS) out.add(a)
        }
        return out
    }

    private fun relaysFor(peer: RemoteLink.Info?): List<String> {
        val out = myRelays().toMutableList()
        if (peer != null) {
            for (r in peer.relays) if (!out.contains(r) && out.size < 2 * RemoteLink.MAX_RELAYS) out.add(r)
        }
        return out
    }

    fun setRelays(text: String?): String {
        val out = ArrayList<String>()
        for (part in (text ?: "").split(Regex("[\\s,]+"))) {
            if (part.isEmpty()) continue
            val a = RemoteLink.relayAddress(part)
            if (a == null) {
                val shortPart = if (part.length > 60) part.substring(0, 60) + "…" else part
                return "\"$shortPart\" isn't an address. Use one like [2001:db8::5]:${RelayLink.DEFAULT_PORT}, 203.0.113.5:${RelayLink.DEFAULT_PORT} or home.example.net."
            }
            if (!out.contains(a)) out.add(a)
        }
        if (out.size > RemoteLink.MAX_RELAYS) return "Up to ${RemoteLink.MAX_RELAYS} relays."
        prefs().edit().putString("relays", TextUtils.join("\n", out)).putBoolean("relaysCleared", out.isEmpty()).apply()
        relayState = ""
        lastSentInfo.clear()
        synchronized(this) { if (remoteOn() && isListening()) startRemote() }
        return ""
    }

    private fun adoptRelays(theirs: List<String>?, name: String?) {
        if (theirs == null || theirs.isEmpty()) return
        val out = ArrayList<String>()
        synchronized(this) {
            if (myRelays().isNotEmpty() || prefs().getBoolean("relaysCleared", false)) return
            for (r in theirs) {
                val a = RemoteLink.relayAddress(r)
                if (a != null && !out.contains(a) && out.size < RemoteLink.MAX_RELAYS) out.add(a)
            }
            if (out.isEmpty()) return
            prefs().edit().putString("relays", TextUtils.join("\n", out)).putBoolean("remoteOn", true).apply()
            relayState = ""
            lastSentInfo.clear()
            if (isListening()) startRemote() else mailbox.updateLines()
        }
        emit("relaysAdopted", "relays", TextUtils.join(", ", out), "name", name ?: "")
    }

    private fun withRelays(infoJson: String): String {
        val mine = myRelays()
        if (mine.isEmpty()) return infoJson
        return try {
            JSONObject(infoJson).apply { put("relays", JSONArray(mine)) }.toString()
        } catch (_: JSONException) {
            infoJson
        }
    }

    fun checkRelays() {
        val relays = myRelays()
        handlers.execute {
            if (relays.isEmpty()) {
                emit("relayCheck", "ok", "false", "error", "Add a relay address first.")
                return@execute
            }
            for (r in relays) {
                var err: String? = null
                var best = -1L
                val ts = relayTargets(listOf(r))
                if (ts.isEmpty()) err = "Couldn't look up $r."
                for (t in ts) {
                    try {
                        val ms = RelayLink.check(t, 6000)
                        if (best < 0 || ms < best) best = ms
                    } catch (_: IOException) {
                        val myV6 = myAddresses().any { it.indexOf(':') >= 0 }
                        if (err == null) {
                            err = if (t.address is Inet6Address && !myV6) {
                                "This phone has no IPv6 on this network, so it can't reach $r."
                            } else {
                                "No answer from $r. Is the relay computer on, with the relay running, and reachable from the internet?"
                            }
                        }
                    }
                }
                if (best >= 0) emit("relayCheck", "ok", "true", "relay", r, "ms", best.toString())
                else emit("relayCheck", "ok", "false", "relay", r, "error", err ?: "unreachable")
            }
        }
    }

    private fun udpTargets(peer: RemoteLink.Info?, port: Int): List<InetSocketAddress> {
        val out = ArrayList<InetSocketAddress>()
        if (peer == null || peer.udpPort <= 0) return out
        val mine = myAddresses()
        for (h in peer.addrs) {
            val b = RemoteLink.literal(h)
            if (b != null && !mine.contains(b.hostAddress) && out.size < 8) out.add(InetSocketAddress(b, port))
        }
        return out
    }

    private fun udpSockets(targets: List<InetSocketAddress>, port: Int): List<DatagramSocket> {
        val out = ArrayList<DatagramSocket>()
        for (m in myAddresses()) {
            val a = RemoteLink.literal(m) ?: continue
            val useful = targets.any { it.address.javaClass == a.javaClass }
            if (!useful) continue
            try {
                out.add(UdpLink.open(a, port))
            } catch (_: IOException) {
            }
            if (out.size >= 4) break
        }
        return out
    }

    private fun forcedPunch(): Boolean = punchMode != "auto"
    private fun lettersAllowed(): Boolean = punchMode == "auto" || punchMode == "line"

    fun setPunchMode(mode: String) {
        if (allowLoopback && (mode in listOf("udp", "tcp", "both", "relay", "line", "auto"))) punchMode = mode
    }

    private fun admitPublic(): Boolean {
        synchronized(publicLock) {
            val minute = System.currentTimeMillis() / 60000
            if (minute != publicMinute) {
                publicMinute = minute
                publicCount = 0
            }
            if (++publicCount > 30) return false
        }
        if (publicActive.incrementAndGet() > 2) {
            publicActive.decrementAndGet()
            return false
        }
        return true
    }

    private fun handlePublic(s: Socket) {
        var key: ByteArray? = null
        try {
            s.soTimeout = 8000
            val frame = RemoteLink.readExact(s.getInputStream(), RemoteLink.KNOCK_LEN)
            if (frame[0] == SyncProtocol.TYPE_INVITE) {
                if (discovery.inviteNearby) return
                val ik = checkInviteKnock(frame)
                if (ik != null) hostInvite(s, ik, null)
                return
            }
            if (!remoteOn()) return
            val who = arrayOfNulls<String>(1)
            val k = knockFromAnyPartner(frame, who) ?: return
            val peerId = who[0] ?: return
            key = synchronized(this) { loadKey(peerId) } ?: return
            s.soTimeout = TIMEOUT_MS
            val host = PartnerHost(s.inetAddress?.hostAddress ?: "", peerId).apply { knock = k }
            if (RemoteLink.serveSession(s.getInputStream(), s.getOutputStream(), key, k.nonce, host, random, SyncCrypto.PBKDF2_ITERATIONS) > 0) {
                lastRoutes[peerId] = "internet"
            }
        } catch (e: Exception) {
            Log.w(TAG, "internet connection rejected: ${e.javaClass.simpleName}")
        } finally {
            SyncCrypto.wipe(key)
            closeQuietly(s)
            publicActive.decrementAndGet()
        }
    }

    private fun remoteFailure(id: String): String {
        val peer = peerInfo(id)
        if (peer == null || peer.isEmpty()) {
            return "Couldn't reach your partner on Wi-Fi, and this phone doesn't know an internet address for them yet. Sync once on the same Wi-Fi with internet sync on for both of you, or use their connection code."
        }
        return "Couldn't reach your partner on Wi-Fi or over the internet. Their phone needs internet sync on and the app open (or Live notifications on). Some mobile networks block direct connections."
    }

    private fun remoteHint(id: String): String {
        val peer = peerInfo(id)
        val myV6 = myAddresses().any { it.indexOf(':') >= 0 }
        val relays = relaysFor(peer)
        if (relays.isNotEmpty() && relayState == "unreachable") {
            return "Couldn't reach the custom relay (${TextUtils.join(", ", relays)}). Community fallback relays work automatically on port 443 with no setup."
        }
        if (relays.isNotEmpty() && relayState == "alone") {
            return "Reached the custom relay, waiting for partner. Automatic community relay fallback will also sync when both apps are active."
        }
        if (peer == null || peer.isEmpty()) {
            return "No direct address saved for partner yet — automatic community fallback will still sync encrypted updates over public relays."
        }
        if (peer.endpoint.isNotEmpty()) {
            return "Couldn't reach ${peer.endpoint} directly. Sync will fall back automatically to outbound community relays."
        }
        if (!myV6) {
            return "This network only provides carrier-NAT IPv4 (no inbound IPv6). Encrypted updates automatically route through outbound community relays."
        }
        return "Couldn't reach partner directly. Outbound community relay fallback handles strict NATs automatically when enabled."
    }

    @Synchronized
    private fun registerNetworkCallback() {
        if (netCallback != null || Build.VERSION.SDK_INT < 24) return
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(n: Network) = networkChanged()
                override fun onLost(n: Network) = networkChanged()
                override fun onLinkPropertiesChanged(n: Network, lp: LinkProperties) = networkChanged()
            }
            cm.registerDefaultNetworkCallback(cb)
            netCallback = cb
        } catch (e: RuntimeException) {
            Log.w(TAG, "no network callback: ${e.javaClass.simpleName}")
        }
    }

    @Synchronized
    private fun unregisterNetworkCallback() {
        val cb = netCallback ?: return
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.unregisterNetworkCallback(cb)
        } catch (_: RuntimeException) {
        }
        netCallback = null
    }

    private fun networkChanged() {
        val now = placesKey(myInfo())
        val def = defaultNetwork()
        val moved = def != null && def != lastNetwork
        if (def != null) lastNetwork = def
        if (moved) {
            mailbox.kickLines(true)
            discovery.lookAgain()
        }
        if (now == lastSeenInfo) return
        lastSeenInfo = now
        if (!moved) mailbox.kickLines(true)
        emit("networkChanged", "changed", "1")
    }

    private fun defaultNetwork(): Network? = try {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        cm?.activeNetwork
    } catch (_: RuntimeException) {
        null
    }

    private fun meetNow(peer: String) {
        Thread({
            val wl = LanSyncStore.awake(ctx, "meet", WINDOW_OPEN_MS + 45_000)
            try {
                runWindow(peer, System.currentTimeMillis() + WINDOW_OPEN_MS, true)
            } catch (e: RuntimeException) {
                Log.w(TAG, "meeting failed: ${e.javaClass.simpleName}")
            } finally {
                LanSyncStore.release(wl)
            }
        }, "pup-sync-meet").apply { isDaemon = true; start() }
    }

    fun canCheckMail(): Boolean = mailbox.canCheckMail()
    fun checkMail(maxMs: Long): Int = mailbox.checkMail(maxMs)
    fun pollCommunityNow(): Int = mailbox.pollCommunityFallback()
    fun ensureLocalIdForPeer(peer: String, myId: String) {
        if (isPeer(peer) && LanSyncStore.ID.matcher(myId).matches() && myId != peer && mailbox.myIdFor(peer).isEmpty()) {
            peerPrefs(peer).edit().putString("myId", myId).apply()
            mailbox.updateLines()
        }
    }

    @Synchronized
    fun registerQrPeer(
        deviceId: String,
        name: String,
        role: String,
        sharedKey: ByteArray,
        myDeviceId: String
    ): Boolean {
        if (!LanSyncStore.ID.matcher(deviceId).matches() || isPeer(deviceId)) return false
        if (peers().size >= MAX_PEERS) return false
        val peerObj = JSONObject().apply {
            put("deviceId", deviceId)
            put("name", name.ifEmpty { "Partner" })
            put("role", role)
        }
        if (LanSyncStore.ID.matcher(myDeviceId).matches()) {
            myInfoJson = JSONObject().apply { put("deviceId", myDeviceId) }.toString()
        }
        storePairing(sharedKey, peerObj, "", DEFAULT_PORT)
        ensureLocalIdForPeer(deviceId, myDeviceId)
        if (!prefs().contains("remoteOn")) {
            prefs().edit().putBoolean("remoteOn", true).apply()
        }
        if (remoteOn() && isListening()) startRemote()
        return true
    }

    fun holdLines(ms: Long) = mailbox.holdLines(ms)

    // ----------------------------------------------------------------- remote & nearby pairing

    @Synchronized
    fun createInvite(infoJson: String?, endpoint: String?): String {
        val r = JSONObject()
        try {
            if (peers().size >= MAX_PEERS) {
                r.put("error", "You're paired with $MAX_PEERS partners, the most this app allows. Unlink one first.")
                return r.toString()
            }
            if (LanSyncStore.parsePeer(infoJson) == null) {
                r.put("error", "Invalid device info.")
                return r.toString()
            }
            val ep = endpoint?.trim() ?: ""
            if (ep.isNotEmpty() && RemoteLink.parseEndpoint(ep, DEFAULT_PORT) == null) {
                r.put("error", "Use a public address like 203.0.113.5:47391 or home.example.net:47391, or leave it empty.")
                return r.toString()
            }
            prefs().edit().putString("myEndpoint", ep).apply()
            stopNearbyLocked()
            joining = null
            joinReply = null
            myInfoJson = infoJson ?: "{}"
            if (!ensureServer()) {
                r.put("error", "Couldn't open a connection on this phone.")
                return r.toString()
            }
            val mine = myInfo()
            if (mine.isEmpty()) {
                if (activePairingCode() == null) stopServer()
                r.put("error", "This network uses carrier-NAT IPv4 without inbound IPv6. Pair with QR Exchange instead (works with zero setup on any NAT); once paired, sync routes automatically via encrypted community relays.")
                return r.toString()
            }
            val inv = RemotePair.Invite.create(RemoteLink.format(mine), System.currentTimeMillis(), random)
            invite = inv
            clearTrace()
            inviteReplyInfo = null
            inviteAttempts = 0
            inviteWrongKnocks = 0
            startPairThread()
            r.put("invite", RemotePair.encodeInvite(inv))
            r.put("expiresAt", inv.expiresAt)
        } catch (_: JSONException) {
        }
        return r.toString()
    }

    @Synchronized
    fun cancelInvite() {
        stopNearbyLocked()
        invite = null
        inviteReplyInfo = null
        joining = null
        joinReply = null
        if (pendingSas != null) sasAnswer.offer(false)
        stopPairThread()
        if (!isPaired() && activePairingCode() == null) stopServer()
    }

    private fun trace(text: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        synchronized(pairTrace) {
            val last = pairTrace.peekLast()
            if (last != null && last.text == text) {
                last.time = time
                last.count += 1
            } else {
                pairTrace.addLast(PairTraceItem(time, text, 1))
                while (pairTrace.size > 6) pairTrace.removeFirst()
            }
        }
        emit("pairTrace", "text", text)
    }

    private fun traceJson(): JSONArray {
        val a = JSONArray()
        synchronized(pairTrace) {
            for (t in pairTrace) a.put("${t.time}  ${t.text}" + if (t.count > 1) " (×${t.count})" else "")
        }
        return a
    }

    private fun clearTrace() = synchronized(pairTrace) { pairTrace.clear() }

    @Synchronized
    fun farPairingActive(): Boolean {
        if (activeInvite() != null && !discovery.inviteNearby) return true
        val j = joining
        return j != null && discovery.nearbyJoin == null && !j.expired(System.currentTimeMillis())
    }

    private fun activeInvite(): RemotePair.Invite? {
        val i = invite ?: return null
        if (i.expired(System.currentTimeMillis()) || inviteAttempts >= RemotePair.MAX_ATTEMPTS) {
            invite = null
            return null
        }
        return i
    }

    fun isReplyToMyInvite(text: String?): Boolean {
        val inv = activeInvite()
        return inv != null && inviteReplyInfo == null && RemotePair.decodeReply(inv, text) != null
    }

    fun useInviteReply(text: String?): String {
        val inv = activeInvite() ?: return "There's no invite waiting. Make a new one."
        val info = RemotePair.decodeReply(inv, text) ?: return "That isn't a reply to this invite. Paste the whole message your partner sent back."
        val i = RemoteLink.parse(info, remoteTestMode)
        if (i == null || i.isEmpty()) return "That reply has no address in it. Ask your partner to try again."
        inviteReplyInfo = info
        trace("Got their reply: trying their phone directly too")
        startPairThread()
        emit("remotePairState", "stage", "meeting")
        return ""
    }

    @Synchronized
    fun isOwnInvite(text: String?): Boolean {
        val inv = RemotePair.decodeInvite(text) ?: return false
        return (invite != null && invite!!.sameAs(inv)) || (joining != null && joining!!.sameAs(inv))
    }

    fun joinInvite(text: String?, infoJson: String?): String {
        val inv = RemotePair.decodeInvite(text)
        synchronized(this) {
            if (peers().size >= MAX_PEERS) return "You're paired with $MAX_PEERS partners, the most this app allows. Unlink one first."
            if (LanSyncStore.parsePeer(infoJson) == null) return "Invalid device info."
            if (inv == null) return "That isn't a Pup Tracker invite. Paste the whole message your partner sent."
            if (inv.expired(System.currentTimeMillis())) return "That invite has expired. Ask your partner for a new one."
            if (RemoteLink.parse(inv.info, remoteTestMode) == null) return "That invite couldn't be read. Ask your partner for a new one."
            if (invite != null && invite!!.sameAs(inv)) return "That's this phone's own invite. Send it to your partner instead."
            if (joining != null && joining!!.sameAs(inv)) return ""
            stopNearbyLocked()
            invite = null
            inviteReplyInfo = null
            myInfoJson = infoJson ?: "{}"
            joining = inv
            joinReply = null
            clearTrace()
        }
        val invNonNull = inv!!
        io.execute { joinFirstTry(invNonNull) }
        return ""
    }

    private fun joinFirstTry(inv: RemotePair.Invite) {
        emit("remotePairState", "stage", "connecting")
        if (tryJoinDirect(inv) || joining !== inv) return
        val host = RemoteLink.parse(inv.info, remoteTestMode)
        if (host != null && host.relays.isNotEmpty()) {
            try {
                val me = myInfo()
                joinReply = if (me.addrs.isEmpty() && me.endpoint.isEmpty()) null else RemotePair.encodeReply(inv, RemoteLink.format(me))
            } catch (_: Exception) {
                joinReply = null
            }
            emit("remotePairState", "stage", "relay")
            startPairThread()
            return
        }
        if (punchPairs(host).isEmpty() && myRelays().isEmpty()) {
            joining = null
            emit("pairResult", "ok", false, "error", "Couldn't reach your partner directly across carrier-NAT IPv4. Use QR Exchange instead (zero configuration), or pair once on the same Wi-Fi — ongoing sync works everywhere via community fallback.")
            return
        }
        try {
            joinReply = RemotePair.encodeReply(inv, RemoteLink.format(myInfo()))
            listener.onSyncEvent("remotePairState", JSONObject().apply {
                put("stage", "needReply")
                put("reply", joinReply)
            })
        } catch (_: Exception) {
            joining = null
            emit("pairResult", "ok", false, "error", "Couldn't prepare a reply. Try again.")
            return
        }
        startPairThread()
    }

    private fun tryJoinDirect(inv: RemotePair.Invite): Boolean {
        if (forcedPunch()) return false
        val targets = directTargets(RemoteLink.parse(inv.info, remoteTestMode))
        if (targets.isNotEmpty()) {
            trace("Trying their phone directly (${targets.size}" + (if (targets.size == 1) " address)" else " addresses)"))
        }
        if (targets.isEmpty() || joining !== inv) return joining !== inv
        val s = RemoteLink.connectFirst(targets, REMOTE_CONNECT_MS) { c ->
            try {
                c.soTimeout = 15_000
                RemoteLink.openInvite(c.getInputStream(), c.getOutputStream(), inv.secret, random)
                true
            } catch (_: Exception) {
                false
            }
        } ?: return joining !== inv
        return try {
            runJoin(Pipe.of(s), inv)
        } finally {
            closeQuietly(s)
        }
    }

    private fun runJoin(s: Pipe, inv: RemotePair.Invite): Boolean {
        sasShown = false
        sasAnswer.clear()
        val nearby = RemotePair.isNearby(inv)
        val nj = discovery.nearbyJoin
        sasNearby = nearby
        return try {
            s.setReadTimeout(PAIR_EXCHANGE_TIMEOUT_MS)
            pairPipe = s
            emit("remotePairState", "stage", "connected")
            val res = RemotePair.join(s.input(), s.out(), inv, myPairInfo(), sasConfirm, random)
            if (nj != null && nj.invite === inv) {
                finishRemotePairing(res, true, nj.host.hostAddress, nj.port, nearby)
            } else {
                finishRemotePairing(res, true, null, DEFAULT_PORT, nearby)
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "remote pairing (joining) failed: ${e.javaClass.simpleName}")
            remotePairFailed(e, false, nearby)
            joining !== inv
        }
    }

    private fun checkInviteKnock(frame: ByteArray): RemoteLink.Knock? {
        val inv = activeInvite() ?: return null
        val k = RemoteLink.verifyInviteKnock(inv.secret, frame)
        if (k == null) {
            if (++inviteWrongKnocks >= RemotePair.MAX_WRONG_KNOCKS) {
                invite = null
                emit("pairResult", "ok", false, "error", "Too many wrong tries, so the invite was cancelled. Make a new one.")
            }
            return null
        }
        if (RemoteLink.isOwn(k.nonce) || !replay.add(k.nonce)) return null
        return k
    }

    private fun hostInvite(s: Socket, k: RemoteLink.Knock, lanHost: String?) {
        val inv = activeInvite()
        if (inv == null || !pairingBusy.compareAndSet(false, true)) return
        try {
            SyncProtocol.writeFrame(s.getOutputStream(), RemoteLink.inviteOk(inv.secret, k.nonce))
            runHostPairing(Pipe.of(s), inv, lanHost)
        } catch (e: Exception) {
            Log.w(TAG, "remote pairing (inviting) failed: ${e.javaClass.simpleName}")
        } finally {
            pairingBusy.set(false)
        }
    }

    private fun runHostPairing(s: Pipe, inv: RemotePair.Invite, lanHost: String?) {
        inviteAttempts++
        sasShown = false
        sasAnswer.clear()
        val nearby = RemotePair.isNearby(inv)
        sasNearby = nearby
        try {
            s.setReadTimeout(PAIR_EXCHANGE_TIMEOUT_MS)
            pairPipe = s
            emit("remotePairState", "stage", "connected")
            val res = RemotePair.host(s.input(), s.out(), inv, myPairInfo(), sasConfirm, random)
            finishRemotePairing(res, false, lanHost, DEFAULT_PORT, nearby)
        } catch (e: Exception) {
            Log.w(TAG, "remote pairing (inviting) failed: ${e.javaClass.simpleName}")
            remotePairFailed(e, true, nearby)
        }
    }

    @Throws(JSONException::class)
    private fun myPairInfo(): String = JSONObject(myInfoJson).apply {
        put("net", RemoteLink.format(myInfo()))
        put("pairKeepalive", 1)
    }.toString()

    // ----------------------------------------------------------------- nearby pairing delegation

    @Synchronized
    fun startNearby(infoJson: String?): String {
        val r = JSONObject()
        try {
            if (peers().size >= MAX_PEERS) {
                r.put("error", "You're paired with $MAX_PEERS partners, the most this app allows. Unlink one first.")
                return r.toString()
            }
            val me = LanSyncStore.parsePeer(infoJson) ?: run {
                r.put("error", "Invalid device info.")
                return r.toString()
            }
            if (LanSyncStore.localAddresses().isEmpty()) {
                r.put("error", "Connect to Wi-Fi first, or turn on one phone's hotspot and connect the other to it.")
                return r.toString()
            }
            stopNearbyLocked()
            joining = null
            joinReply = null
            stopPairThread()
            myInfoJson = infoJson ?: "{}"
            if (!ensureServer()) {
                r.put("error", "Couldn't open a local connection.")
                return r.toString()
            }
            val inv = RemotePair.nearbyInvite(System.currentTimeMillis(), random)
            invite = inv
            discovery.inviteNearby = true
            inviteReplyInfo = null
            inviteAttempts = 0
            inviteWrongKnocks = 0
            discovery.announceNearby(inv, server!!.localPort, me.optString("name", "Partner"))
            r.put("expiresAt", inv.expiresAt)
        } catch (_: JSONException) {
        }
        return r.toString()
    }

    @Synchronized
    fun stopNearby() {
        val was = discovery.inviteNearby || discovery.nearbyJoin != null
        if (was && pendingSas != null) sasAnswer.offer(false)
        stopNearbyLocked()
        if (was) {
            invite = null
            joining = null
        }
        if (!isPaired() && activePairingCode() == null && activeInvite() == null && joining == null) stopServer()
    }

    @Synchronized
    private fun stopNearbyLocked() {
        discovery.stopNearbyLocked {
            if (activeInvite() != null) invite = null
        }
    }

    @Synchronized
    fun debugAddNearby(host: String, port: Int, name: String, inviteText: String): Boolean =
        discovery.debugAddNearby(host, port, name, inviteText)

    fun joinNearby(key: String, infoJson: String?): String {
        val n: LanSyncDiscovery.Nearby
        synchronized(this) {
            if (peers().size >= MAX_PEERS) return "You're paired with $MAX_PEERS partners, the most this app allows. Unlink one first."
            if (LanSyncStore.parsePeer(infoJson) == null) return "Invalid device info."
            if (pairingBusy.get() || pendingSas != null) return ""
            val found = discovery.nearbyFound[key]
            if (found == null || found.invite.expired(System.currentTimeMillis())) {
                return "That phone isn't looking any more. Ask them to tap \"We're together\" again."
            }
            n = found
            discovery.unregisterNearbyAnnouncement()
            invite = null
            myInfoJson = infoJson ?: "{}"
            discovery.nearbyJoin = n
            joining = n.invite
            joinReply = null
        }
        io.execute {
            emit("remotePairState", "stage", "connecting")
            var s: Socket? = null
            try {
                s = connect(n.host, n.port, 15_000)
                RemoteLink.openInvite(s.getInputStream(), s.getOutputStream(), n.invite.secret, random)
            } catch (_: Exception) {
                closeQuietly(s)
                synchronized(this@LanSync) {
                    if (discovery.nearbyJoin !== n) return@execute
                    joining = null
                    discovery.nearbyJoin = null
                    if (pairingBusy.get()) return@execute
                    stopNearbyLocked()
                }
                emit("pairResult", "ok", "false", "nearby", "true", "error", "Couldn't connect to ${n.name}'s phone. If you both tapped each other's name, tap \"We're together\" again and let just one of you pick the other.")
                return@execute
            }
            try {
                runJoin(Pipe.of(s), n.invite)
            } finally {
                closeQuietly(s)
            }
        }
        return ""
    }

    // ----------------------------------------------------------------- SAS confirm & completion

    @Throws(Exception::class)
    private fun askSas(number: String, peerInfo: String): Boolean {
        val peer = LanSyncStore.parsePeer(peerInfo) ?: return false
        sasShown = true
        val d = JSONObject().apply {
            put("number", number)
            put("peer", peer)
            put("nearby", sasNearby)
        }
        pendingSas = d
        listener.onSyncEvent("remotePairVerify", d)
        val yes = sasAnswer.poll(RemotePair.CONFIRM_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        pendingSas = null
        return yes == true
    }

    private val sasConfirm = object : RemotePair.Confirm {
        override fun confirm(number: String, peerInfo: String): Boolean = askSas(number, peerInfo)
        override fun peerStopped() {
            sasAnswer.offer(false)
        }
        override fun beforeNumber() {
            try {
                pairPipe?.setReadTimeout(RemotePair.CONFIRM_TIMEOUT_MS + 60_000)
            } catch (_: IOException) {
            }
        }
    }

    fun confirmRemotePair(yes: Boolean) {
        if (pendingSas != null) sasAnswer.offer(yes)
    }

    private fun remotePairFailed(e: Exception, hosting: Boolean, nearby: Boolean) {
        pendingSas = null
        val byPartner = e is RemotePair.NotConfirmed && e.byPartner
        if (nearby) {
            synchronized(this) {
                invite = null
                joining = null
                stopNearbyLocked()
            }
            val msg = if (sasShown || e is RemotePair.NotConfirmed) {
                (if (byPartner) "The other phone said no, or the connection dropped. Nothing was saved."
                else "The number wasn't confirmed on both phones, so nothing was saved.") +
                    " If the numbers were different, someone else on this network tried to pair: try again, or use a phone's hotspot."
            } else {
                "The connection dropped before the number came up. Tap the button again on both phones."
            }
            emit("pairResult", "ok", "false", "nearby", "true", "error", msg)
            return
        }
        trace("The connection dropped while pairing (${e.javaClass.simpleName})")
        if (sasShown || e is RemotePair.NotConfirmed) {
            if (hosting) invite = null else joining = null
            val msg = (if (byPartner) {
                "Your partner's phone said the numbers didn't match, or the connection dropped. "
            } else {
                "Pairing stopped because the number wasn't confirmed on both phones. "
            }) + "Nothing was saved. If the numbers were different, someone else may have seen the invite: make a new one and send it another way."
            emit("pairResult", "ok", false, "error", msg)
        } else if (hosting && activeInvite() == null) {
            emit("pairResult", "ok", false, "error", "The connection kept breaking, so the invite was used up. Make a new one.")
        } else {
            emit("remotePairState", "stage", if (hosting) "waiting" else "retrying")
        }
    }

    @Throws(Exception::class)
    private fun finishRemotePairing(res: RemotePair.Result, initiator: Boolean, lanHost: String?, lanPort: Int, nearby: Boolean) {
        val peer = LanSyncStore.parsePeer(res.peerInfo) ?: throw IOException("bad peer info")
        val net = JSONObject(res.peerInfo).optString("net", "")
        val id = peer.optString("deviceId")
        synchronized(this) {
            if (!roomFor(id)) throw IOException("too many partners")
            storePairing(res.key, peer, lanHost ?: "", if (lanHost == null) DEFAULT_PORT else lanPort)
            if (!nearby) prefs().edit().putBoolean("remoteOn", true).apply()
            stopNearbyLocked()
            invite = null
            inviteReplyInfo = null
            joining = null
            joinReply = null
            pendingSas = null
            if (foreground || background) {
                ensureServer()
                discovery.startNsd()
                if (remoteOn()) startRemote()
            }
        }
        SyncCrypto.wipe(res.key)
        val netInfo = RemoteLink.parse(net, remoteTestMode)
        if (netInfo != null) adoptRelays(netInfo.relays, peer.optString("name"))
        storePeerInfo(id, net, true)
        rememberKnown(id, myInfo())
        stopPairThread()
        listener.onSyncEvent("pairResult", JSONObject().apply {
            put("ok", true)
            put("initiator", initiator)
            put("peer", peer)
            put("remote", !nearby)
            put("nearby", nearby)
        })
    }

    @Synchronized
    private fun startPairThread() {
        if (pairThread?.isAlive == true) return
        pairThread = Thread({ pairLoop() }, "pup-pair-punch").apply { isDaemon = true; start() }
    }

    @Synchronized
    private fun stopPairThread() {
        if (pairThread != null && pairThread !== Thread.currentThread()) pairThread!!.interrupt()
        pairThread = null
    }

    private fun pairLoop() {
        val me = Thread.currentThread()
        var first = true
        try {
            while (!me.isInterrupted) {
                val now = System.currentTimeMillis()
                var start = now - now % WINDOW_MS
                if (now - start > 1500) start += WINDOW_MS
                val j0 = joining
                val now1 = first && (if (j0 != null) hasRelays(j0) else activeInvite() != null && myRelays().isNotEmpty())
                if (now1) start = now
                first = false
                try {
                    if (start > now) Thread.sleep(start - now)
                } catch (_: InterruptedException) {
                    return
                }
                synchronized(this) { if (pairThread !== me) return }
                val hosting = activeInvite()
                val join = joining
                if (hosting == null && join == null) return
                if (join != null && join.expired(System.currentTimeMillis())) {
                    joining = null
                    emit("pairResult", "ok", false, "error", "The invite expired before the phones could reach each other. Ask your partner for a new one.")
                    return
                }
                val open = if (hosting != null && join == null && inviteReplyInfo == null) WINDOW_MS - 2500 else WINDOW_OPEN_MS
                try {
                    pairWindow(hosting, join, start + open, now1)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "pairing window failed: ${e.javaClass.simpleName}")
                }
                val after = System.currentTimeMillis()
                try {
                    if (after < start + WINDOW_OPEN_MS) Thread.sleep(start + WINDOW_OPEN_MS - after)
                } catch (_: InterruptedException) {
                    return
                }
            }
        } finally {
            synchronized(this) {
                if (pairThread === me) pairThread = null
                if (!foreground && !background && !isPaired() && activeInvite() == null && joining == null && activePairingCode() == null) {
                    stopServer()
                }
            }
        }
    }

    private fun hasRelays(inv: RemotePair.Invite): Boolean {
        val i = RemoteLink.parse(inv.info, remoteTestMode)
        return i != null && i.relays.isNotEmpty()
    }

    private fun pairWindow(hosting: RemotePair.Invite?, join: RemotePair.Invite?, deadline: Long, skipDirect: Boolean) {
        val peer: RemoteLink.Info?
        if (join != null) {
            if (!skipDirect && tryJoinDirect(join)) return
            peer = RemoteLink.parse(join.info, remoteTestMode)
        } else {
            val reply = inviteReplyInfo
            if (reply == null && myRelays().isEmpty()) return
            peer = if (reply == null) null else RemoteLink.parse(reply, remoteTestMode)
        }
        val inv = join ?: hosting ?: return
        val met = punchBoth(peer, inv.secret, deadline)
        if (met == null) {
            val rs = relayState
            trace(when (rs) {
                "alone" -> "At the relay computer; their phone didn't come this time"
                "unreachable" -> "Couldn't reach the relay computer"
                else -> "Couldn't reach their phone this time"
            })
            return
        }
        trace("Met their phone (" + when (met.via) {
            "relay" -> "through the relay computer"
            "punch" -> "direct, TCP"
            else -> "direct, UDP"
        } + ")")
        val s = met.pipe
        try {
            s.setReadTimeout(15_000)
            val role = RemoteLink.negotiate(s.input(), s.out(), inv.secret, join != null, replay, random)
            trace(if (role == RemoteLink.ROLE_NONE) "Both phones are waiting for an invite: one of you should join instead" else "Connected: getting the number ready")
            if (join != null && role == RemoteLink.ROLE_CLIENT) runJoin(s, join)
            else if (join == null && role == RemoteLink.ROLE_HOST && hosting != null && pairingBusy.compareAndSet(false, true)) {
                try {
                    runHostPairing(s, hosting, null)
                } finally {
                    pairingBusy.set(false)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "pairing punch failed: ${e.javaClass.simpleName}")
            trace("Their phone didn't answer (${e.javaClass.simpleName})")
            if (join != null && joining === join && (e is SocketTimeoutException || e is EOFException || e.message == "connection closed")) {
                emit("remotePairState", "stage", "noAnswer")
            }
        } finally {
            s.close()
        }
    }

    // ----------------------------------------------------------------- helpers

    @Throws(IOException::class)
    private fun connect(addr: InetAddress, port: Int, readTimeoutMs: Int = TIMEOUT_MS, connectMs: Int = LAN_CONNECT_MS): Socket {
        val s = Socket()
        s.connect(InetSocketAddress(addr, port), connectMs)
        s.soTimeout = readTimeoutMs
        return s
    }

    private fun closeQuietly(s: Socket?) {
        try {
            s?.close()
        } catch (_: IOException) {
        }
    }

    private fun storePairing(key: ByteArray, peer: JSONObject, host: String, port: Int) {
        val wrapped = LanSyncStore.wrap(key) ?: return
        val id = peer.optString("deviceId")
        discovery.stopNsd()
        lastRoutes.remove(id)
        lastSentInfo.remove(id)
        lastSentInfoAt.remove(id)
        peerPrefs(id).edit().clear()
            .putString("key", wrapped)
            .putString("peerDeviceId", peer.optString("deviceId"))
            .putString("peerName", peer.optString("name"))
            .putString("peerRole", peer.optString("role"))
            .putString("peerHost", host)
            .putInt("peerPort", port)
            .putLong("pairedAt", System.currentTimeMillis())
            .commit()
        val ids = peers().toMutableList()
        if (!ids.contains(id)) {
            ids.add(id)
            LanSyncStore.setPeers(ctx, ids)
        }
        mailbox.sentHash.remove(id)
        mailbox.heardHash.remove(id)
        try {
            val me = JSONObject(myInfoJson).optString("deviceId", "")
            if (LanSyncStore.ID.matcher(me).matches() && me != id) peerPrefs(id).edit().putString("myId", me).apply()
        } catch (_: JSONException) {
        }
        mailbox.updateLines()
    }

    private fun emit(type: String, vararg kv: String) {
        try {
            val d = JSONObject()
            var i = 0
            while (i + 1 < kv.size) {
                d.put(kv[i], kv[i + 1])
                i += 2
            }
            if (d.has("ok")) d.put("ok", d.optString("ok") == "true")
            listener.onSyncEvent(type, d)
        } catch (_: JSONException) {
        }
    }

    private fun emitFail(peer: String, type: String, error: String) {
        try {
            listener.onSyncEvent(type, JSONObject().apply {
                put("ok", false)
                put("error", error)
                put("peer", peer)
            })
        } catch (_: JSONException) {
        }
    }

    private fun emit(type: String, k1: String, v1: Boolean, k2: String, v2: String) {
        try {
            listener.onSyncEvent(type, JSONObject().apply {
                put(k1, v1)
                put(k2, v2)
            })
        } catch (_: JSONException) {
        }
    }

    companion object {
        const val DEFAULT_PORT = LanSyncStore.DEFAULT_PORT
        private const val TAG = "PupSync"
        const val MAX_PEERS = LanSyncStore.MAX_PEERS
        private const val PAIRING_TTL_MS = 10 * 60 * 1000L
        private const val MAX_PAIRING_FAILURES = 5
        private const val TIMEOUT_MS = 30_000
        private const val MEDIA_TIMEOUT_MS = 8_000
        private const val LAN_CONNECT_MS = 6000
        private const val LAN_QUICK_MS = 1500
        private const val REMOTE_CONNECT_MS = 5000
        private const val PAIR_EXCHANGE_TIMEOUT_MS = 20_000
        private const val WINDOW_MS = 30_000L
        private const val WINDOW_OPEN_MS = 12_000L
        private const val PENDING_MS = 15 * 60_000L
        private const val BG_RECENT_MS = 2 * 60_000L
        private const val BG_IDLE_MS = 6 * 60_000L
        private const val RECENT_USE_MS = 30 * 60_000L
        private const val WINDOW_DIRECT_MS = 1500L
        const val ACTION_PUNCH_WAKE = "com.puptracker.app.PUNCH_WAKE"
        private const val ADDR_RESEND_MS = 30 * 60 * 1000L
        private const val CODE_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000L
        private const val UDP_GRACE_MS = 1500L
        const val DISCOVERY_BURST_MS = LanSyncDiscovery.DISCOVERY_BURST_MS
        const val CHECK_QUIET_MS = LanSyncMailbox.CHECK_QUIET_MS

        @JvmStatic
        fun proofFiles(c: Context): ProofFiles = ProofFiles(File(c.filesDir, "proof"))

        @JvmStatic
        fun slotEvery(foreground: Boolean, waiting: Boolean, sinceActive: Long): Long {
            if (foreground) return WINDOW_MS
            return if (waiting || sinceActive < RECENT_USE_MS) BG_RECENT_MS else BG_IDLE_MS
        }

        @JvmStatic
        fun relaysIn(infoJson: String?): List<String> {
            val out = ArrayList<String>()
            if (infoJson == null) return out
            try {
                val a = JSONObject(infoJson).optJSONArray("relays") ?: return out
                for (i in 0 until a.length()) {
                    if (out.size >= RemoteLink.MAX_RELAYS) break
                    val r = RemoteLink.relayAddress(a.optString(i, ""))
                    if (r != null && !out.contains(r)) out.add(r)
                }
            } catch (_: Exception) {
            }
            return out
        }

        @JvmStatic
        fun fromOf(json: String?): String? = LanSyncMailbox.fromOf(json)

        @JvmStatic
        fun contentHash(payloadJson: String?): String? = LanSyncMailbox.contentHash(payloadJson)

        internal fun relayTargets(relays: List<String>): List<InetSocketAddress> {
            val out = ArrayList<InetSocketAddress>()
            for (r in relays) {
                val hp = RemoteLink.parseEndpoint(r, RelayLink.DEFAULT_PORT) ?: continue
                val port = hp[1].toInt()
                val literal = RemoteLink.literal(hp[0])
                if (literal != null) {
                    out.add(InetSocketAddress(literal, port))
                    continue
                }
                try {
                    var v4 = false
                    var v6 = false
                    for (a in InetAddress.getAllByName(hp[0])) {
                        if (a.isAnyLocalAddress || a.isMulticastAddress) continue
                        val six = a is Inet6Address
                        if (if (six) v6 else v4) continue
                        if (six) v6 = true else v4 = true
                        out.add(InetSocketAddress(a, port))
                    }
                } catch (_: IOException) {
                }
            }
            return out
        }
    }
}
