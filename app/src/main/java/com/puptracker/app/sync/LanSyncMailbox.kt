package com.puptracker.app.sync

import android.content.Context
import android.text.TextUtils
import android.util.Log
import com.puptracker.app.mesh.CommunityRelayClient
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Always-on relay lines, sealed letters, background mailbox checks, and letter-based sync/ringing (2.5).
 */
internal class LanSyncMailbox(
    private val ctx: Context,
    private val random: SecureRandom,
    private val ownerLock: Any,
    private val mergeLock: Any,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun remoteOn(): Boolean
        fun isPaired(): Boolean
        fun isForeground(): Boolean
        fun isBackground(): Boolean
        fun isPunchAlive(): Boolean
        fun isPeer(id: String): Boolean
        fun peers(): List<String>
        fun loadKey(peer: String): ByteArray?
        fun relaysForPeer(peer: String): List<String>
        fun relayTargets(relays: List<String>): List<InetSocketAddress>
        fun myRelays(): List<String>
        fun markActive(now: Long)
        fun setLastRoute(peer: String, via: String)
        fun onMergeFromPartner(peer: String, payloadJson: String): String
        fun hasWaitingWork(peer: String): Boolean
        fun waitingPayload(peer: String): String?
        fun clearWaitingPayload(peer: String, expectedPayload: String)
        fun pendingPeersSnapshot(): List<String>
        fun meetNow(peer: String)
        fun emit(type: String, vararg kv: String)
        fun communityClient(): CommunityRelayClient
        fun autoCommunityFallbackOn(): Boolean
    }

    private class Interest {
        val claims = ArrayList<ByteArray>()
        val watches = ArrayList<ByteArray>()
        val sig = StringBuilder()
    }

    private val lines = HashMap<String, RelayLine>()
    private val lineSigs = HashMap<String, String>()
    @Volatile
    private var myInboxes: Map<String, String> = HashMap()
    @Volatile
    private var theirInboxes: Map<String, String> = HashMap()
    @Volatile
    private var lineRelays: Map<String, List<String>> = HashMap()

    private val letterWork = Executors.newSingleThreadExecutor()
    val sentHash = ConcurrentHashMap<String, String>()
    private val sentHashAt = ConcurrentHashMap<String, Long>()
    val heardHash = ConcurrentHashMap<String, String>()
    private val lastRing = ConcurrentHashMap<String, Long>()
    private val testAnswers = ConcurrentHashMap<String, LinkedBlockingQueue<Boolean>>()
    private val recentNow = ConcurrentHashMap<String, Long>()

    @Volatile
    private var checking = false
    @Volatile
    private var holdUntil = 0L
    @Volatile
    var letterMissed = false
    private val redeliverTries = ConcurrentHashMap<RelayLine, Int>()
    private val redelivering: MutableSet<RelayLine> = Collections.synchronizedSet(HashSet())

    fun myIdFor(peer: String): String = LanSyncStore.peerPrefs(ctx, peer).getString("myId", "") ?: ""

    fun learnMyId(peer: String, payloadJson: String) {
        val id = fromOf(payloadJson) ?: return
        if (id == peer || !callbacks.isPeer(peer) || id == myIdFor(peer)) return
        LanSyncStore.peerPrefs(ctx, peer).edit().putString("myId", id).apply()
        updateLines()
    }

    fun updateLines() {
        val mine = HashMap<String, String>()
        val theirs = HashMap<String, String>()
        val covering = HashMap<String, List<String>>()
        val want = LinkedHashMap<String, Interest>()
        synchronized(ownerLock) {
            val on = callbacks.remoteOn() &&
                (checking || holdUntil > System.currentTimeMillis() || callbacks.isPunchAlive())
            if (on) {
                for (peer in callbacks.peers()) {
                    val me = myIdFor(peer)
                    if (me.isEmpty()) continue
                    val key = callbacks.loadKey(peer) ?: continue
                    try {
                        val claim = Mailbox.interest(key, me)
                        val myIn = Mailbox.inbox(Mailbox.claim(key, me))
                        val theirIn = Mailbox.inbox(Mailbox.claim(key, peer))
                        val rs = ArrayList<String>()
                        for (r in callbacks.relaysForPeer(peer)) {
                            var interest = want[r]
                            if (interest == null) {
                                if (want.size >= MAX_LINES) continue
                                interest = Interest()
                                want[r] = interest
                            }
                            if (interest.claims.size >= RelayLine.MAX_INTEREST) continue
                            interest.claims.add(claim)
                            interest.watches.add(theirIn)
                            interest.sig.append(RelayLine.hex(myIn, 0, 32)).append(',')
                            rs.add(r)
                        }
                        if (rs.isNotEmpty()) {
                            mine[RelayLine.hex(myIn, 0, 32)] = peer
                            theirs[RelayLine.hex(theirIn, 0, 32)] = peer
                            covering[peer] = rs
                        }
                    } catch (e: GeneralSecurityException) {
                        Log.w(TAG, "no mailbox for a partner: ${e.javaClass.simpleName}")
                    } finally {
                        SyncCrypto.wipe(key)
                    }
                }
            }
            myInboxes = mine
            theirInboxes = theirs
            lineRelays = covering

            val it = lines.entries.iterator()
            while (it.hasNext()) {
                val e = it.next()
                if (!want.containsKey(e.key)) {
                    e.value.close()
                    lineSigs.remove(e.key)
                    it.remove()
                }
            }
            for ((relay, interest) in want) {
                var l = lines[relay]
                if (l == null) {
                    l = RelayLine(relay, { callbacks.relayTargets(listOf(relay)) }, LINE_PING_MINUTES, lineHandler)
                    lines[relay] = l
                    l.setInterest(interest.claims, interest.watches)
                    lineSigs[relay] = interest.sig.toString()
                    l.start()
                } else if (interest.sig.toString() != lineSigs[relay]) {
                    l.setInterest(interest.claims, interest.watches)
                    lineSigs[relay] = interest.sig.toString()
                }
            }
        }
        if (want.isNotEmpty() || covering.isNotEmpty()) {
            callbacks.emit("lineChanged", "lines", want.size.toString())
        }
    }

    fun closeLines() = synchronized(ownerLock) {
        redeliverTries.clear()
        for (l in lines.values) l.close()
        lines.clear()
        lineSigs.clear()
        myInboxes = HashMap()
        theirInboxes = HashMap()
        lineRelays = HashMap()
    }

    fun linesNeedKick(now: Long): Boolean = synchronized(ownerLock) {
        for (l in lines.values) {
            if (!l.isConnected() || now - l.lastHeard() > l.pingMinutes() * 60_000L + 60_000L) return true
        }
        return false
    }

    fun kickLines(all: Boolean) {
        val ls = synchronized(ownerLock) { ArrayList(lines.values) }
        val now = System.currentTimeMillis()
        for (l in ls) {
            when {
                all -> {
                    l.resetPing()
                    l.kick(false)
                }
                !l.isConnected() -> l.kick(false)
                now - l.lastHeard() > l.pingMinutes() * 60_000L + 60_000L -> l.kick(true)
            }
        }
    }

    fun redeliverAllMissed() {
        val ls = synchronized(ownerLock) { ArrayList(lines.values) }
        redeliverTries.clear()
        for (l in ls) redeliverLater(l, 4000)
    }

    fun canCheckMail(): Boolean {
        if (!callbacks.isPaired() || !callbacks.remoteOn()) return false
        if (callbacks.autoCommunityFallbackOn()) return true
        for (peer in callbacks.peers()) {
            if (callbacks.relaysForPeer(peer).isNotEmpty()) return true
        }
        return false
    }

    fun checkMail(maxMs: Long): Int {
        val end = System.currentTimeMillis() + maxMs
        val ls: List<RelayLine>
        synchronized(ownerLock) {
            if (callbacks.isForeground() || callbacks.isBackground() || checking || !canCheckMail()) return 0
            checking = true
            updateLines()
            ls = ArrayList(lines.values)
        }
        var reached = 0
        try {
            if (callbacks.autoCommunityFallbackOn()) {
                pollCommunityFallback()
                if (callbacks.communityClient().telemetry.reachableCount > 0) {
                    reached++
                }
            }
            if (ls.isEmpty()) return reached
            while (System.currentTimeMillis() < end) {
                if (ls.all { it.isConnected() }) break
                Thread.sleep(250)
            }
            for (l in ls) if (l.isConnected()) reached++
            if (reached == 0) return 0
            while (System.currentTimeMillis() < end) {
                var last = 0L
                for (l in ls) last = maxOf(last, l.lastHeard())
                if (System.currentTimeMillis() - last >= CHECK_QUIET_MS) break
                Thread.sleep(250)
            }
            val f = letterWork.submit { }
            f.get(maxOf(1L, end - System.currentTimeMillis()), TimeUnit.MILLISECONDS)
            Thread.sleep(1000)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (e: ExecutionException) {
            Log.w(TAG, "mail check: ${e.javaClass.simpleName}")
        } catch (e: TimeoutException) {
            Log.w(TAG, "mail check: ${e.javaClass.simpleName}")
        } catch (e: RuntimeException) {
            Log.w(TAG, "mail check: ${e.javaClass.simpleName}")
        } finally {
            synchronized(ownerLock) {
                checking = false
                if (!callbacks.isForeground() && !callbacks.isBackground() && holdUntil <= System.currentTimeMillis() && !callbacks.isPunchAlive()) {
                    closeLines()
                }
            }
        }
        return reached
    }

    fun holdLines(ms: Long) {
        synchronized(ownerLock) {
            val now = System.currentTimeMillis()
            if (callbacks.isForeground() || callbacks.isBackground() || !canCheckMail()) return
            val held = holdUntil > now
            holdUntil = maxOf(holdUntil, now + ms)
            if (held) return
            updateLines()
        }
        try {
            while (true) {
                val left = holdUntil - System.currentTimeMillis()
                if (left <= 0) break
                Thread.sleep(minOf(left, 1000L))
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            synchronized(ownerLock) {
                if (holdUntil <= System.currentTimeMillis() && !callbacks.isForeground() && !callbacks.isBackground() && !checking && !callbacks.isPunchAlive()) {
                    closeLines()
                }
            }
        }
    }

    private fun linesFor(peer: String, onlyWherePresent: Boolean): List<RelayLine> {
        val rs = lineRelays[peer] ?: return emptyList()
        val theirs = theirInbox(peer)
        val out = ArrayList<RelayLine>()
        synchronized(ownerLock) {
            for (r in rs) {
                val l = lines[r]
                if (l == null || !l.isConnected()) continue
                val here = theirs != null && l.isPresent(theirs)
                if (here) out.add(0, l) else if (!onlyWherePresent) out.add(l)
            }
        }
        return out
    }

    private fun theirInbox(peer: String): String? {
        for ((k, v) in theirInboxes) if (v == peer) return k
        return null
    }

    fun partnerOnLine(peer: String): Boolean = linesFor(peer, true).isNotEmpty()

    fun covered(peer: String): Boolean {
        val ls = linesFor(peer, false)
        if (ls.isEmpty()) return false
        if (partnerOnLine(peer) || LanSyncStore.peerPrefs(ctx, peer).getLong("mailInSeq", 0) > 0) return true
        val seen = LanSyncStore.peerPrefs(ctx, peer).getString("lineSeen", "") ?: ""
        for (l in ls) if (seenOn(seen, l.name)) return true
        return false
    }

    private fun seenOn(seen: String, relay: String): Boolean = "\n$seen\n".contains("\n$relay\n")

    private fun markSeen(peer: String, relay: String) {
        val p = LanSyncStore.peerPrefs(ctx, peer)
        val seen = p.getString("lineSeen", "") ?: ""
        if (seenOn(seen, relay) || !callbacks.isPeer(peer)) return
        val keep = ArrayList<String>()
        for (r in seen.split('\n')) {
            if (r.isNotEmpty() && keep.size < 2 * RemoteLink.MAX_RELAYS) keep.add(r)
        }
        keep.add(relay)
        p.edit().putString("lineSeen", TextUtils.join("\n", keep)).apply()
    }

    fun allCovered(): Boolean {
        val ids = callbacks.peers()
        if (ids.isEmpty()) return false
        for (id in ids) if (!covered(id)) return false
        return true
    }

    private fun nextSeq(peer: String): Long = synchronized(ownerLock) {
        val p = LanSyncStore.peerPrefs(ctx, peer)
        val n = maxOf(p.getLong("mailOutSeq", 0) + 1, System.currentTimeMillis())
        p.edit().putLong("mailOutSeq", n).apply()
        n
    }

    private fun postLetter(peer: String, kind: Byte, slot: Int, payload: String): Int {
        val ls = linesFor(peer, slot == Mailbox.SLOT_NOW)
        val me = myIdFor(peer)
        if (ls.isEmpty() || me.isEmpty()) return -1
        val key = synchronized(ownerLock) { callbacks.loadKey(peer) } ?: return -1
        var best = -1
        try {
            val inbox = Mailbox.inbox(Mailbox.claim(key, peer))
            val pass = Mailbox.postPass(key, peer)
            val blob = Mailbox.seal(
                key,
                inbox,
                slot,
                Mailbox.Letter(kind, nextSeq(peer), System.currentTimeMillis(), me, peer, payload),
                random
            )
            if (blob.size > MAX_LETTER) return -1
            for (l in ls) {
                try {
                    val st = l.post(inbox, pass, slot != Mailbox.SLOT_NOW, slot, blob, 25_000)
                    if (st > 0) best = maxOf(best, 0) or st
                } catch (e: IOException) {
                    Log.w(TAG, "letter not posted: ${e.message}")
                }
            }
        } catch (e: GeneralSecurityException) {
            Log.w(TAG, "letter not sealed: ${e.javaClass.simpleName}")
        } finally {
            SyncCrypto.wipe(key)
        }
        return best
    }

    fun syncByLetter(peer: String, payloadJson: String): Boolean {
        if (!covered(peer)) return false
        val h = contentHash(payloadJson)
        val now = System.currentTimeMillis()
        if (h != null && h == heardHash[peer]) {
            callbacks.emit("syncResult", "peer", peer, "ok", "true", "via", "relay", "same", "1")
            return true
        }
        val at = sentHashAt[peer]
        if (h != null && h == sentHash[peer] && at != null && now - at < 10 * 60_000) {
            callbacks.emit("syncResult", "peer", peer, "ok", "true", "via", "relay", "queued", if (partnerOnLine(peer)) "0" else "1")
            return true
        }
        val st = postLetter(peer, Mailbox.SYNC, Mailbox.SLOT_SYNC, payloadJson)
        if (st <= 0) return false
        if (h != null) {
            sentHash[peer] = h
            sentHashAt[peer] = now
        }
        callbacks.setLastRoute(peer, "relay")
        callbacks.markActive(now)
        callbacks.emit("syncResult", "peer", peer, "ok", "true", "via", "relay", "queued", if ((st and RelayLine.NOW) != 0) "0" else "1")
        return true
    }

    fun syncByCommunityFallback(peer: String, payloadJson: String, isReply: Boolean = false): Boolean {
        if (!callbacks.remoteOn() || !callbacks.autoCommunityFallbackOn() || !callbacks.isPeer(peer)) return false
        val me = myIdFor(peer)
        if (me.isEmpty()) return false
        val h = contentHash(payloadJson)
        val now = System.currentTimeMillis()
        if (!isReply && h != null && h == heardHash[peer]) {
            callbacks.emit("syncResult", "peer", peer, "ok", "true", "via", "community", "same", "1")
            return true
        }
        val at = sentHashAt[peer]
        if (!isReply && h != null && h == sentHash[peer] && at != null && now - at < 90_000L) {
            callbacks.emit("syncResult", "peer", peer, "ok", "true", "via", "community", "queued", "0")
            return true
        }
        val key = synchronized(ownerLock) { callbacks.loadKey(peer) } ?: return false
        val tagHex: String
        val blob: ByteArray
        val slot = if (isReply) Mailbox.SLOT_REPLY else Mailbox.SLOT_SYNC
        try {
            val inbox = Mailbox.inbox(Mailbox.claim(key, peer))
            val inboxHex = RelayLine.hex(inbox, 0, 32)
            tagHex = CommunityRelayClient.deriveBlindedTag(key, "mbox", inboxHex)
            blob = Mailbox.seal(
                key,
                inbox,
                slot,
                Mailbox.Letter(if (isReply) Mailbox.REPLY else Mailbox.SYNC, nextSeq(peer), now, me, peer, payloadJson),
                random
            )
        } catch (e: GeneralSecurityException) {
            Log.w(TAG, "community seal failed: ${e.javaClass.simpleName}")
            return false
        } finally {
            SyncCrypto.wipe(key)
        }
        if (blob.size > CommunityRelayClient.MAX_CIPHER_BYTES) return false
        val res = callbacks.communityClient().publishEncryptedPayload(tagHex, blob, CommunityRelayClient.PAYLOAD_PREFIX_MBOX)
        if (res.ackedRelays <= 0) return false
        if (h != null) {
            sentHash[peer] = h
            sentHashAt[peer] = now
        }
        callbacks.setLastRoute(peer, "community")
        callbacks.markActive(now)
        if (!isReply) {
            callbacks.emit("syncResult", "peer", peer, "ok", "true", "via", "community", "queued", "0")
        }
        return true
    }

    fun testByCommunityFallback(peer: String): Boolean {
        if (!callbacks.remoteOn() || !callbacks.autoCommunityFallbackOn() || !callbacks.isPeer(peer)) return false
        val me = myIdFor(peer)
        if (me.isEmpty()) return false
        val key = synchronized(ownerLock) { callbacks.loadKey(peer) } ?: return false
        val tagHex: String
        val blob: ByteArray
        try {
            val inbox = Mailbox.inbox(Mailbox.claim(key, peer))
            val inboxHex = RelayLine.hex(inbox, 0, 32)
            tagHex = CommunityRelayClient.deriveBlindedTag(key, "mbox", inboxHex)
            blob = Mailbox.seal(
                key,
                inbox,
                Mailbox.SLOT_NOW,
                Mailbox.Letter(Mailbox.TEST, nextSeq(peer), System.currentTimeMillis(), me, peer, ""),
                random
            )
        } catch (_: GeneralSecurityException) {
            return false
        } finally {
            SyncCrypto.wipe(key)
        }
        val res = callbacks.communityClient().publishEncryptedPayload(tagHex, blob, CommunityRelayClient.PAYLOAD_PREFIX_MBOX)
        if (res.ackedRelays > 0) {
            pollCommunityFallback(listOf(peer))
            return true
        }
        return false
    }

    fun pollCommunityFallback(targetPeers: List<String> = emptyList()): Int {
        if (!callbacks.remoteOn() || !callbacks.autoCommunityFallbackOn()) return 0
        val peersToPoll = if (targetPeers.isEmpty()) callbacks.peers() else targetPeers
        if (peersToPoll.isEmpty()) return 0

        data class PollTarget(val peer: String, val me: String, val myInbox: ByteArray)
        val tagMap = LinkedHashMap<String, PollTarget>()
        val allTags = mutableListOf<String>()
        val now = System.currentTimeMillis()
        for (peer in peersToPoll) {
            val me = myIdFor(peer)
            if (me.isEmpty()) continue
            val key = synchronized(ownerLock) { callbacks.loadKey(peer) } ?: continue
            try {
                val myInbox = Mailbox.inbox(Mailbox.claim(key, me))
                val myInboxHex = RelayLine.hex(myInbox, 0, 32)
                val dayTags = CommunityRelayClient.recentDayTags(key, "mbox", myInboxHex, now)
                val target = PollTarget(peer, me, myInbox)
                dayTags.forEach { t ->
                    tagMap[t] = target
                    allTags.add(t)
                }
            } catch (_: GeneralSecurityException) {
            } finally {
                SyncCrypto.wipe(key)
            }
        }
        if (allTags.isEmpty()) return 0

        val sinceSec = (now / 1000L) - (2L * 86_400L)
        val fetched = callbacks.communityClient().fetchByBlindedTags(
            blindedTagsHex = allTags,
            sinceSec = sinceSec,
            expectedPrefix = CommunityRelayClient.PAYLOAD_PREFIX_MBOX
        )
        var applied = 0
        for (item in fetched.items) {
            val target = tagMap[item.blindedTag] ?: continue
            val key = synchronized(ownerLock) { callbacks.loadKey(target.peer) } ?: continue
            val letter: Mailbox.Letter? = try {
                var opened: Mailbox.Letter? = null
                for (slot in intArrayOf(Mailbox.SLOT_SYNC, Mailbox.SLOT_REPLY, Mailbox.SLOT_NOW)) {
                    opened = try {
                        Mailbox.open(key, target.myInbox, slot, item.payloadBytes)
                    } catch (_: GeneralSecurityException) {
                        null
                    }
                    if (opened != null) break
                }
                opened
            } finally {
                SyncCrypto.wipe(key)
            }
            if (letter == null || letter.from != target.peer || letter.to != target.me) continue
            callbacks.markActive(System.currentTimeMillis())
            if (letter.kind == Mailbox.TEST || letter.kind == Mailbox.TEST_BACK || letter.kind == Mailbox.MEET) {
                continue
            }
            val p = LanSyncStore.peerPrefs(ctx, target.peer)
            if (letter.seq <= p.getLong("mailInSeq", 0L) || (letter.kind != Mailbox.SYNC && letter.kind != Mailbox.REPLY)) {
                continue
            }
            val reply = try {
                synchronized(mergeLock) { callbacks.onMergeFromPartner(target.peer, letter.payload) }
            } catch (_: Exception) {
                continue
            }
            p.edit().putLong("mailInSeq", letter.seq).putLong("lastSync", System.currentTimeMillis()).apply()
            callbacks.setLastRoute(target.peer, "community")
            applied++
            val theirs = contentHash(letter.payload)
            if (theirs != null) heardHash[target.peer] = theirs
            if (letter.kind == Mailbox.SYNC && reply.indexOf("\"format\"") >= 0) {
                learnMyId(target.peer, reply)
                val ours = contentHash(reply)
                if (ours == null || ours != theirs) {
                    syncByCommunityFallback(target.peer, reply, isReply = true)
                }
            }
        }
        return applied
    }

    private val lineHandler = object : RelayLine.Handler {
        override fun onState(line: RelayLine, connected: Boolean, problem: String) {
            callbacks.emit("lineChanged", "relay", line.name, "ok", if (connected) "true" else "false", "problem", problem)
            if (connected) {
                try {
                    letterWork.execute { sendAllWaiting() }
                } catch (_: RuntimeException) {
                }
            }
        }

        override fun onPresence(line: RelayLine, inboxHex: String, present: Boolean) {
            val peer = theirInboxes[inboxHex] ?: return
            callbacks.emit("lineChanged", "peer", peer, "online", if (present) "1" else "0")
            if (present) {
                markSeen(peer, line.name)
                try {
                    letterWork.execute { ringIfWaiting(peer) }
                } catch (_: RuntimeException) {
                }
            }
        }

        override fun onLetter(line: RelayLine, inboxHex: String, id: ByteArray, slot: Int, blob: ByteArray) {
            val wl = LanSyncStore.awake(ctx, "line", 60_000)
            try {
                letterWork.execute {
                    try {
                        takeLetter(line, inboxHex, id, slot, blob)
                    } catch (e: RuntimeException) {
                        Log.w(TAG, "letter failed: ${e.javaClass.simpleName}")
                    } finally {
                        LanSyncStore.release(wl)
                    }
                }
            } catch (_: RuntimeException) {
                LanSyncStore.release(wl)
            }
        }
    }

    private fun takeLetter(line: RelayLine, inboxHex: String, id: ByteArray, slot: Int, blob: ByteArray) {
        val peer = myInboxes[inboxHex] ?: return
        val kept = slot != Mailbox.SLOT_NOW
        val key = synchronized(ownerLock) { callbacks.loadKey(peer) } ?: return
        val l: Mailbox.Letter = try {
            Mailbox.open(key, RelayLine.unhex(inboxHex), slot, blob)
        } catch (_: GeneralSecurityException) {
            if (kept) line.ack(id)
            return
        } finally {
            SyncCrypto.wipe(key)
        }
        if (peer != l.from || myIdFor(peer) != l.to) {
            if (kept) line.ack(id)
            return
        }
        callbacks.markActive(System.currentTimeMillis())
        if (!kept) {
            if (kotlin.math.abs(System.currentTimeMillis() - l.at) > LETTER_FRESH_MS ||
                recentNow.put("$peer|${l.seq}", l.at) != null
            ) {
                return
            }
            if (recentNow.size > 64) recentNow.clear()
            when (l.kind) {
                Mailbox.TEST -> postLetter(peer, Mailbox.TEST_BACK, Mailbox.SLOT_NOW, "")
                Mailbox.TEST_BACK -> testAnswers[peer]?.offer(true)
                Mailbox.MEET -> callbacks.meetNow(peer)
            }
            return
        }
        val p = LanSyncStore.peerPrefs(ctx, peer)
        if (l.seq <= p.getLong("mailInSeq", 0) || (l.kind != Mailbox.SYNC && l.kind != Mailbox.REPLY)) {
            line.ack(id)
            return
        }
        val reply: String = try {
            synchronized(mergeLock) { callbacks.onMergeFromPartner(peer, l.payload) }
        } catch (e: Exception) {
            Log.w(TAG, "letter not merged: ${e.javaClass.simpleName}")
            letterMissed = true
            val n: Int
            synchronized(redeliverTries) {
                val was = redeliverTries[line]
                n = if (was == null) 1 else was + 1
                redeliverTries[line] = n
            }
            if (n <= 3) redeliverLater(line, REDELIVER_MS * n)
            return
        }
        p.edit().putLong("mailInSeq", l.seq).putLong("lastSync", System.currentTimeMillis()).apply()
        line.ack(id)
        redeliverTries.remove(line)
        callbacks.setLastRoute(peer, "relay")
        val theirs = contentHash(l.payload)
        if (theirs != null) heardHash[peer] = theirs
        if (reply.indexOf("\"format\"") < 0) return
        learnMyId(peer, reply)
        if (l.kind != Mailbox.SYNC) {
            callbacks.emit("lineChanged", "peer", peer, "synced", "1")
            return
        }
        val ours = contentHash(reply)
        if (ours != null && ours == theirs) return
        if (postLetter(peer, Mailbox.REPLY, Mailbox.SLOT_REPLY, reply) > 0 && ours != null) {
            sentHash[peer] = ours
            sentHashAt[peer] = System.currentTimeMillis()
        }
    }

    private fun redeliverLater(line: RelayLine, ms: Long) {
        if (!redelivering.add(line)) return
        Thread({
            try {
                Thread.sleep(ms)
                letterMissed = false
                line.redeliver()
            } catch (_: InterruptedException) {
            } finally {
                redelivering.remove(line)
            }
        }, "pup-relay-redeliver").apply { isDaemon = true; start() }
    }

    private fun ringIfWaiting(peer: String) {
        sendWaitingByLetter(peer)
        if (callbacks.hasWaitingWork(peer)) ring(peer)
    }

    private fun sendWaitingByLetter(peer: String) {
        val payload = callbacks.waitingPayload(peer) ?: return
        if (!covered(peer)) return
        if (!syncByLetter(peer, payload)) return
        callbacks.clearWaitingPayload(peer, payload)
    }

    private fun sendAllWaiting() {
        for (id in callbacks.pendingPeersSnapshot()) ringIfWaiting(id)
    }

    fun ringAsync(peer: String) {
        try {
            letterWork.execute { ring(peer) }
        } catch (_: RuntimeException) {
        }
    }

    private fun ring(peer: String) {
        val now = System.currentTimeMillis()
        val last = lastRing[peer]
        if (last != null && now - last < RING_EVERY_MS) return
        if (!partnerOnLine(peer)) return
        lastRing[peer] = now
        val st = postLetter(peer, Mailbox.MEET, Mailbox.SLOT_NOW, "")
        if (st > 0 && (st and RelayLine.NOW) != 0) callbacks.meetNow(peer)
    }

    fun testByLetter(peer: String): Boolean? {
        if (!partnerOnLine(peer)) return null
        val q = LinkedBlockingQueue<Boolean>()
        testAnswers[peer] = q
        return try {
            if (postLetter(peer, Mailbox.TEST, Mailbox.SLOT_NOW, "") <= 0) return null
            q.poll(15, TimeUnit.SECONDS) != null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } finally {
            testAnswers.remove(peer, q)
        }
    }

    fun lineStatus(): JSONArray {
        val a = JSONArray()
        synchronized(ownerLock) {
            for (l in lines.values) {
                try {
                    a.put(
                        JSONObject().apply {
                            put("relay", l.name)
                            put("connected", l.isConnected())
                            put("problem", l.problem())
                        }
                    )
                } catch (_: JSONException) {
                }
            }
        }
        return a
    }

    fun shutdown() {
        letterWork.shutdownNow()
    }

    companion object {
        private const val TAG = "PupSync"
        private const val LINE_PING_MINUTES = 8
        const val LINE_CHECK_MS = 15 * 60_000L
        const val LETTER_FRESH_MS = 3 * 60_000L
        const val RING_EVERY_MS = 30_000L
        const val MAX_LINES = 3
        const val MAX_LETTER = 9 shl 20
        const val CHECK_QUIET_MS = 3000L
        private const val REDELIVER_MS = 45_000L

        @JvmStatic
        fun fromOf(json: String?): String? {
            if (json == null) return null
            val i = json.indexOf("\"from\":\"")
            if (i < 0 || i > 400) return null
            val start = i + 8
            val end = json.indexOf('"', start)
            if (end < 0) return null
            val id = json.substring(start, end)
            return if (LanSyncStore.ID.matcher(id).matches()) id else null
        }

        @JvmStatic
        fun contentHash(payloadJson: String?): String? {
            if (payloadJson == null) return null
            return try {
                val o = JSONObject(payloadJson)
                val d = o.optJSONObject("data") ?: return null
                val members = d.optJSONObject("members")
                if (members != null) {
                    val it = members.keys()
                    while (it.hasNext()) {
                        members.optJSONObject(it.next())?.remove("updatedAt")
                    }
                }
                val md = MessageDigest.getInstance("SHA-256")
                val h = md.digest(d.toString().toByteArray(StandardCharsets.UTF_8))
                RelayLine.hex(h, 0, 16)
            } catch (_: Exception) {
                null
            }
        }
    }
}
