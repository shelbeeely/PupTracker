package com.puptracker.app.sync

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.net.Inet4Address
import java.net.InetAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Handles mDNS / NSD paired-peer discovery and "We're together" nearby invite announcements.
 */
internal class LanSyncDiscovery(
    private val ctx: Context,
    private val allowLoopback: Boolean,
    private val ownerLock: Any,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun serverPort(): Int?
        fun peers(): List<String>
        fun isPeer(id: String): Boolean
        fun loadKey(peer: String): ByteArray?
        fun isForeground(): Boolean
        fun isBackground(): Boolean
        fun allCovered(): Boolean
        fun activeInvite(): RemotePair.Invite?
        fun onPeerResolved(peer: String, host: String, port: Int)
        fun emit(type: String, vararg kv: String)
    }

    class Nearby(
        val key: String,
        val name: String,
        val host: InetAddress,
        val port: Int,
        val invite: RemotePair.Invite
    )

    private var nsd: NsdManager? = null
    private val registrations = HashMap<String, NsdManager.RegistrationListener>()
    private var discovery: NsdManager.DiscoveryListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var nsdNames: Map<String, String> = HashMap()
    private var discoveryAt: Long = 0L

    @Volatile
    var inviteNearby: Boolean = false
    @Volatile
    var nearbyJoin: Nearby? = null
    val nearbyFound = LinkedHashMap<String, Nearby>()
    private var nearbyReg: NsdManager.RegistrationListener? = null
    private var nearbyDisc: NsdManager.DiscoveryListener? = null
    private var nearbyLock: WifiManager.MulticastLock? = null
    private val nearbyResolve = LinkedBlockingQueue<NsdServiceInfo>()
    private var nearbyResolver: Thread? = null

    private fun nsdManager(): NsdManager? {
        if (nsd == null) nsd = ctx.getSystemService(Context.NSD_SERVICE) as? NsdManager
        return nsd
    }

    private fun serviceName(peer: String): String? {
        val key = callbacks.loadKey(peer) ?: return null
        return try {
            "pup-${SyncCrypto.fingerprint(key)}"
        } finally {
            SyncCrypto.wipe(key)
        }
    }

    fun startNsd() = synchronized(ownerLock) {
        val port = callbacks.serverPort() ?: return
        if (registrations.isNotEmpty()) {
            startDiscovery()
            return
        }
        val names = HashMap<String, String>()
        for (id in callbacks.peers()) {
            val n = serviceName(id)
            if (n != null) names[n] = id
        }
        if (names.isEmpty()) return
        nsdNames = names
        try {
            val mgr = nsdManager() ?: return
            for ((svcName, peerId) in names) {
                val info = NsdServiceInfo().apply {
                    serviceName = svcName
                    serviceType = SERVICE_TYPE
                    setPort(port)
                }
                val reg = object : NsdManager.RegistrationListener {
                    override fun onServiceRegistered(i: NsdServiceInfo) {}
                    override fun onRegistrationFailed(i: NsdServiceInfo, err: Int) {}
                    override fun onServiceUnregistered(i: NsdServiceInfo) {}
                    override fun onUnregistrationFailed(i: NsdServiceInfo, err: Int) {}
                }
                registrations[peerId] = reg
                mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, reg)
            }
        } catch (_: Exception) {
        }
        startDiscovery()
    }

    fun startDiscovery() = synchronized(ownerLock) {
        val mgr = nsdManager()
        if (discovery != null || mgr == null || registrations.isEmpty()) return
        val names = nsdNames
        try {
            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wm != null) {
                multicastLock = wm.createMulticastLock("pup-sync").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
            val disc = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(t: String) {}
                override fun onDiscoveryStopped(t: String) {}
                override fun onStartDiscoveryFailed(t: String, e: Int) {}
                override fun onStopDiscoveryFailed(t: String, e: Int) {}
                override fun onServiceLost(i: NsdServiceInfo) {}
                override fun onServiceFound(i: NsdServiceInfo) {
                    val n = i.serviceName ?: return
                    for ((svcPrefix, peerId) in names) {
                        if (n.startsWith(svcPrefix)) {
                            resolve(i, peerId)
                            return
                        }
                    }
                }
            }
            discovery = disc
            mgr.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, disc)
            discoveryAt = System.currentTimeMillis()
        } catch (_: Exception) {
        }
        if (!callbacks.isForeground()) trimDiscoveryLater()
    }

    fun stopDiscovery() = synchronized(ownerLock) {
        try {
            val d = discovery
            val m = nsd
            if (m != null && d != null) m.stopServiceDiscovery(d)
        } catch (_: Exception) {
        }
        try {
            multicastLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        discovery = null
        multicastLock = null
    }

    fun trimDiscovery() = synchronized(ownerLock) {
        if (discovery == null || callbacks.isForeground()) return
        if (System.currentTimeMillis() - discoveryAt < DISCOVERY_BURST_MS - 1000) return
        if (callbacks.allCovered()) stopDiscovery()
    }

    fun trimDiscoveryLater() {
        Thread({
            try {
                Thread.sleep(DISCOVERY_BURST_MS)
            } catch (_: InterruptedException) {
                return@Thread
            }
            trimDiscovery()
        }, "pup-sync-look").apply { isDaemon = true; start() }
    }

    fun lookAgain() = synchronized(ownerLock) {
        if (!(callbacks.isForeground() || callbacks.isBackground()) || registrations.isEmpty()) return
        if (discovery != null) {
            if (!callbacks.isForeground()) {
                discoveryAt = System.currentTimeMillis()
                trimDiscoveryLater()
            }
            return
        }
        startDiscovery()
    }

    @Suppress("DEPRECATION")
    private fun resolve(found: NsdServiceInfo, peer: String) {
        try {
            nsdManager()?.resolveService(found, object : NsdManager.ResolveListener {
                override fun onResolveFailed(i: NsdServiceInfo, e: Int) {}
                override fun onServiceResolved(i: NsdServiceInfo) {
                    val h = i.host ?: return
                    val ha = h.hostAddress ?: return
                    if (!LanSyncStore.isAllowedPeer(h, allowLoopback) || LanSyncStore.localAddresses().contains(ha)) return
                    if (h !is Inet4Address) return
                    var resolved = false
                    synchronized(ownerLock) {
                        if (!callbacks.isPeer(peer)) return
                        callbacks.onPeerResolved(peer, ha, i.port)
                        resolved = true
                    }
                    if (resolved) callbacks.emit("peerFound", "peer", peer, "host", ha, "port", i.port.toString())
                }
            })
        } catch (_: Exception) {
        }
    }

    fun stopNsd() = synchronized(ownerLock) {
        val m = nsd
        for (reg in registrations.values) {
            try {
                m?.unregisterService(reg)
            } catch (_: Exception) {
            }
        }
        registrations.clear()
        stopDiscovery()
    }

    // ----------------------------------------------------------------- nearby pairing

    fun announceNearby(inv: RemotePair.Invite, port: Int, name: String) {
        val mine = RemotePair.nearbyServiceName(inv)
        try {
            val m = nsdManager() ?: return
            val info = NsdServiceInfo().apply {
                serviceName = mine
                serviceType = SERVICE_TYPE
                setPort(port)
                setAttribute("n", if (name.length > 32) name.substring(0, 32) else name)
                setAttribute("i", RemotePair.encodeNearby(inv))
            }
            val reg = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(i: NsdServiceInfo) {}
                override fun onRegistrationFailed(i: NsdServiceInfo, err: Int) {
                    Log.w(TAG, "nearby: announce failed $err")
                }
                override fun onServiceUnregistered(i: NsdServiceInfo) {}
                override fun onUnregistrationFailed(i: NsdServiceInfo, err: Int) {}
            }
            nearbyReg = reg
            m.registerService(info, NsdManager.PROTOCOL_DNS_SD, reg)

            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wm != null) {
                nearbyLock = wm.createMulticastLock("pup-nearby").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
            nearbyResolver = Thread({ resolveNearbyLoop() }, "pup-nearby").apply { isDaemon = true; start() }
            val disc = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(t: String) {}
                override fun onDiscoveryStopped(t: String) {}
                override fun onStartDiscoveryFailed(t: String, e: Int) {
                    Log.w(TAG, "nearby: discovery failed $e")
                }
                override fun onStopDiscoveryFailed(t: String, e: Int) {}
                override fun onServiceFound(i: NsdServiceInfo) {
                    val n = i.serviceName
                    if (n != null && n.startsWith(RemotePair.NEARBY_PREFIX) && !n.startsWith(mine)) {
                        nearbyResolve.offer(i)
                    }
                }
                override fun onServiceLost(i: NsdServiceInfo) {
                    val n = i.serviceName
                    val gone = synchronized(ownerLock) { n != null && nearbyFound.remove(n) != null }
                    if (gone) callbacks.emit("nearbyFound", "count", "-1")
                }
            }
            nearbyDisc = disc
            m.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, disc)
        } catch (e: Exception) {
            Log.w(TAG, "nearby: ${e.javaClass.simpleName}")
        }
    }

    fun unregisterNearbyAnnouncement() {
        val reg = nearbyReg
        if (reg != null) {
            try {
                nsdManager()?.unregisterService(reg)
            } catch (_: Exception) {
            }
            nearbyReg = null
        }
    }

    fun stopNearbyLocked(clearActiveInvite: () -> Unit) = synchronized(ownerLock) {
        unregisterNearbyAnnouncement()
        nearbyDisc?.let {
            try {
                nsdManager()?.stopServiceDiscovery(it)
            } catch (_: Exception) {
            }
        }
        try {
            nearbyLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        nearbyResolver?.interrupt()
        nearbyDisc = null
        nearbyLock = null
        nearbyResolver = null
        nearbyResolve.clear()
        nearbyFound.clear()
        if (inviteNearby) {
            inviteNearby = false
            clearActiveInvite()
        }
        nearbyJoin = null
    }

    @Suppress("DEPRECATION")
    private fun resolveNearbyLoop() {
        val me = Thread.currentThread()
        while (!me.isInterrupted) {
            val found = try {
                nearbyResolve.poll(30, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                return
            } ?: continue
            val done = CountDownLatch(1)
            try {
                nsdManager()?.resolveService(found, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(i: NsdServiceInfo, e: Int) {
                        if (e == NsdManager.FAILURE_ALREADY_ACTIVE) {
                            Handler(Looper.getMainLooper()).postDelayed({ nearbyResolve.offer(found) }, 1000)
                        }
                        done.countDown()
                    }
                    override fun onServiceResolved(i: NsdServiceInfo) {
                        try {
                            addNearby(i)
                        } finally {
                            done.countDown()
                        }
                    }
                })
                done.await(10, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                return
            } catch (_: Exception) {
            }
        }
    }

    private fun addNearby(i: NsdServiceInfo) {
        val h = i.host ?: return
        val ha = h.hostAddress ?: return
        if (!LanSyncStore.isAllowedPeer(h, allowLoopback) || LanSyncStore.localAddresses().contains(ha)) return
        if (h !is Inet4Address) return
        val a = i.attributes ?: return
        val nb = a["n"]
        val ib = a["i"]
        if (nb == null || ib == null) return
        val inv = RemotePair.decodeNearby(String(ib, StandardCharsets.US_ASCII))
        val svcName = i.serviceName ?: return
        if (inv == null || inv.expired(System.currentTimeMillis()) || !svcName.startsWith(RemotePair.nearbyServiceName(inv))) return
        var name = String(nb, StandardCharsets.UTF_8).replace(Regex("[\\p{Cntrl}]"), "").trim()
        if (name.isEmpty()) name = "Partner"
        if (name.length > 32) name = name.substring(0, 32)
        synchronized(ownerLock) {
            if (!inviteNearby) return
            nearbyFound[svcName] = Nearby(svcName, name, h, i.port, inv)
        }
        callbacks.emit("nearbyFound", "count", "1")
    }

    fun debugAddNearby(host: String, port: Int, name: String, inviteText: String): Boolean {
        if (!allowLoopback || !inviteNearby) return false
        val h = LanSyncStore.parseAllowedHost(host, allowLoopback) ?: return false
        val inv = RemotePair.decodeNearby(inviteText) ?: return false
        val key = RemotePair.nearbyServiceName(inv)
        nearbyFound[key] = Nearby(key, name, h, port, inv)
        callbacks.emit("nearbyFound", "count", "1")
        return true
    }

    companion object {
        private const val TAG = "PupSync"
        private const val SERVICE_TYPE = "_puptracker._tcp"
        const val DISCOVERY_BURST_MS = 60_000L
    }
}
