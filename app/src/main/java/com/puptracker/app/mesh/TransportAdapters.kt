package com.puptracker.app.mesh

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.aware.AttachCallback
import android.net.wifi.aware.DiscoverySessionCallback
import android.net.wifi.aware.PeerHandle
import android.net.wifi.aware.PublishConfig
import android.net.wifi.aware.PublishDiscoverySession
import android.net.wifi.aware.WifiAwareManager
import android.net.wifi.aware.WifiAwareSession
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Interchangeable platform-native transport adapter abstraction for Pup Tracker's decentralized mesh.
 */
interface MeshTransportAdapter {
    val type: TransportType
    fun start(localPeerId: String, servicePort: Int)
    fun stop()
    fun status(): TransportStatus
    fun sendPayload(peer: DiscoveredPeer, bytes: ByteArray): Boolean
}

class MdnsLanTransport(
    private val context: Context,
    private val onEndpointDiscovered: (peerHint: String, host: String, port: Int, transport: TransportType) -> Unit
) : MeshTransportAdapter {
    override val type = TransportType.MDNS_LAN
    private val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private var regListener: NsdManager.RegistrationListener? = null
    private var discListener: NsdManager.DiscoveryListener? = null
    @Volatile
    private var active = false
    @Volatile
    private var detail = "Idle"
    private val foundHosts = ConcurrentHashMap<String, String>()

    override fun start(localPeerId: String, servicePort: Int) {
        if (nsd == null || active || servicePort <= 0) return
        try {
            val info = NsdServiceInfo().apply {
                serviceName = "puptracker-${localPeerId.takeLast(8)}"
                serviceType = SERVICE_TYPE
                port = servicePort
            }
            val reg = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                    active = true
                    detail = "Advertising on LAN :$servicePort"
                }
                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    detail = "mDNS register err $errorCode"
                }
                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                    active = false
                }
                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
            }
            regListener = reg
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, reg)

            val disc = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {
                    active = true
                }
                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    if (serviceInfo.serviceName.endsWith(localPeerId.takeLast(8))) return
                    @Suppress("DEPRECATION")
                    nsd.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(si: NsdServiceInfo, code: Int) = Unit
                        override fun onServiceResolved(resolved: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            val host = resolved.host?.hostAddress ?: return
                            foundHosts[resolved.serviceName] = "$host:${resolved.port}"
                            onEndpointDiscovered(resolved.serviceName, host, resolved.port, TransportType.MDNS_LAN)
                        }
                    })
                }
                override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                    foundHosts.remove(serviceInfo.serviceName)
                }
                override fun onDiscoveryStopped(serviceType: String) = Unit
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            }
            discListener = disc
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, disc)
        } catch (e: Exception) {
            detail = e.message ?: "mDNS unavailable"
        }
    }

    override fun stop() {
        regListener?.let { runCatching { nsd?.unregisterService(it) } }
        discListener?.let { runCatching { nsd?.stopServiceDiscovery(it) } }
        regListener = null
        discListener = null
        active = false
    }

    override fun status(): TransportStatus = TransportStatus(
        type = type,
        label = type.label,
        supported = nsd != null,
        available = nsd != null,
        active = active,
        peerCount = foundHosts.size,
        detail = detail
    )

    override fun sendPayload(peer: DiscoveredPeer, bytes: ByteArray): Boolean = false

    companion object {
        const val SERVICE_TYPE = "_puptracker-p2p._udp."
    }
}

class BleTransportAdapter(
    private val context: Context,
    private val onBlePeerBeacon: (peerTag: String, rssi: Int) -> Unit
) : MeshTransportAdapter {
    override val type = TransportType.BLE
    private val app = context.applicationContext
    private val hasFeature = app.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)
    private val btAdapter: BluetoothAdapter?
        get() = (app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private var scanCb: ScanCallback? = null
    private var advCb: AdvertiseCallback? = null
    @Volatile
    private var active = false
    @Volatile
    private var detail = "Standby"
    private val beacons = ConcurrentHashMap<String, Long>()

    private fun missingPermission(): String? {
        return if (Build.VERSION.SDK_INT >= 31) {
            when {
                ContextCompat.checkSelfPermission(app, Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED ->
                    Manifest.permission.BLUETOOTH_SCAN
                ContextCompat.checkSelfPermission(app, Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED ->
                    Manifest.permission.BLUETOOTH_ADVERTISE
                else -> null
            }
        } else {
            if (ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                Manifest.permission.ACCESS_FINE_LOCATION
            } else null
        }
    }

    @SuppressLint("MissingPermission")
    override fun start(localPeerId: String, servicePort: Int) {
        if (!hasFeature) {
            detail = "No BLE radio"
            return
        }
        val missing = missingPermission()
        if (missing != null) {
            detail = "Permission needed"
            return
        }
        val adapter = btAdapter
        if (adapter == null || !adapter.isEnabled) {
            detail = "Bluetooth is off"
            return
        }
        if (active) return
        try {
            val scanner = adapter.bluetoothLeScanner
            val cb = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    val data = result.scanRecord?.getServiceData(SERVICE_UUID) ?: return
                    val tag = String(data, StandardCharsets.UTF_8).trim()
                    if (tag.isNotEmpty() && tag != localPeerId.takeLast(12)) {
                        beacons[tag] = System.currentTimeMillis()
                        onBlePeerBeacon(tag, result.rssi)
                    }
                }
            }
            scanCb = cb
            val filter = ScanFilter.Builder().setServiceUuid(SERVICE_UUID).build()
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build()
            scanner?.startScan(listOf(filter), settings, cb)

            val advertiser = adapter.bluetoothLeAdvertiser
            val acb = object : AdvertiseCallback() {
                override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                    active = true
                    detail = "BLE beacon active"
                }
                override fun onStartFailure(errorCode: Int) {
                    detail = "BLE scan only (adv $errorCode)"
                }
            }
            advCb = acb
            val advSettings = AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
                .setConnectable(false)
                .build()
            val advData = AdvertiseData.Builder()
                .addServiceUuid(SERVICE_UUID)
                .addServiceData(SERVICE_UUID, localPeerId.takeLast(12).toByteArray(StandardCharsets.UTF_8))
                .build()
            advertiser?.startAdvertising(advSettings, advData, acb)
            active = true
            detail = "Scanning & advertising BLE"
        } catch (e: Exception) {
            detail = e.message ?: "BLE unavailable"
        }
    }

    @SuppressLint("MissingPermission")
    override fun stop() {
        val adapter = btAdapter
        if (missingPermission() == null && adapter != null) {
            scanCb?.let { runCatching { adapter.bluetoothLeScanner?.stopScan(it) } }
            advCb?.let { runCatching { adapter.bluetoothLeAdvertiser?.stopAdvertising(it) } }
        }
        scanCb = null
        advCb = null
        active = false
    }

    override fun status(): TransportStatus {
        val missing = missingPermission()
        val enabled = btAdapter?.isEnabled == true
        return TransportStatus(
            type = type,
            label = type.label,
            supported = hasFeature,
            available = hasFeature && enabled && missing == null,
            active = active && enabled,
            permissionMissing = missing,
            peerCount = beacons.size,
            detail = if (missing != null) "Grant Bluetooth permission" else if (!enabled) "Enable Bluetooth" else detail
        )
    }

    override fun sendPayload(peer: DiscoveredPeer, bytes: ByteArray): Boolean = false

    companion object {
        val SERVICE_UUID: ParcelUuid = ParcelUuid(UUID.fromString("0000F9A1-0000-1000-8000-00805F9B34FB"))
    }
}

class WifiDirectTransportAdapter(
    private val context: Context,
    private val onP2pPeersCount: (Int, List<String>) -> Unit
) : MeshTransportAdapter {
    override val type = TransportType.WIFI_DIRECT
    private val app = context.applicationContext
    private val hasFeature = app.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)
    private val manager = app.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var channel: WifiP2pManager.Channel? = null
    @Volatile
    private var active = false
    @Volatile
    private var detail = "Standby"
    @Volatile
    private var peerCount = 0

    private fun missingPermission(): String? {
        return if (Build.VERSION.SDK_INT >= 33) {
            if (ContextCompat.checkSelfPermission(app, Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED) {
                Manifest.permission.NEARBY_WIFI_DEVICES
            } else null
        } else {
            if (ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                Manifest.permission.ACCESS_FINE_LOCATION
            } else null
        }
    }

    @SuppressLint("MissingPermission")
    override fun start(localPeerId: String, servicePort: Int) {
        if (!hasFeature || manager == null) {
            detail = "No Wi-Fi Direct hardware"
            return
        }
        if (missingPermission() != null) {
            detail = "Nearby Wi-Fi permission needed"
            return
        }
        try {
            if (channel == null) {
                channel = manager.initialize(app, Looper.getMainLooper(), null)
            }
            val ch = channel ?: return
            manager.discoverPeers(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    active = true
                    detail = "Discovering P2P Wi-Fi peers"
                    manager.requestPeers(ch) { list ->
                        val devices: Collection<WifiP2pDevice> = list?.deviceList ?: emptyList()
                        peerCount = devices.size
                        onP2pPeersCount(devices.size, devices.mapNotNull { it.deviceName })
                    }
                }
                override fun onFailure(reason: Int) {
                    active = false
                    detail = "Wi-Fi Direct standby (code $reason)"
                }
            })
        } catch (e: Exception) {
            detail = e.message ?: "Wi-Fi Direct unavailable"
        }
    }

    override fun stop() {
        val ch = channel
        val mgr = manager
        if (ch != null && mgr != null && missingPermission() == null) {
            runCatching { mgr.stopPeerDiscovery(ch, null) }
        }
        active = false
    }

    override fun status(): TransportStatus {
        val missing = missingPermission()
        return TransportStatus(
            type = type,
            label = type.label,
            supported = hasFeature && manager != null,
            available = hasFeature && manager != null && missing == null,
            active = active,
            permissionMissing = missing,
            peerCount = peerCount,
            detail = if (missing != null) "Grant Nearby Wi-Fi permission" else detail
        )
    }

    override fun sendPayload(peer: DiscoveredPeer, bytes: ByteArray): Boolean = false
}

class WifiAwareTransportAdapter(
    private val context: Context
) : MeshTransportAdapter {
    override val type = TransportType.WIFI_AWARE
    private val app = context.applicationContext
    private val hasFeature = Build.VERSION.SDK_INT >= 26 &&
        app.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE)
    private var session: WifiAwareSession? = null
    private var pubSession: PublishDiscoverySession? = null
    @Volatile
    private var active = false
    @Volatile
    private var detail = if (Build.VERSION.SDK_INT >= 26 && hasFeature) "Ready" else "Unsupported on device"
    @Volatile
    private var peerCount = 0

    private fun missingPermission(): String? {
        return if (Build.VERSION.SDK_INT >= 33) {
            if (ContextCompat.checkSelfPermission(app, Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED) {
                Manifest.permission.NEARBY_WIFI_DEVICES
            } else null
        } else if (Build.VERSION.SDK_INT >= 26) {
            if (ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                Manifest.permission.ACCESS_FINE_LOCATION
            } else null
        } else null
    }

    @SuppressLint("MissingPermission")
    override fun start(localPeerId: String, servicePort: Int) {
        if (Build.VERSION.SDK_INT < 26 || !hasFeature) return
        if (missingPermission() != null) {
            detail = "Nearby Wi-Fi permission needed"
            return
        }
        val mgr = app.getSystemService(Context.WIFI_AWARE_SERVICE) as? WifiAwareManager ?: return
        if (!mgr.isAvailable) {
            detail = "Wi-Fi Aware currently unavailable"
            return
        }
        if (active) return
        try {
            mgr.attach(object : AttachCallback() {
                override fun onAttached(s: WifiAwareSession) {
                    session = s
                    val cfg = PublishConfig.Builder()
                        .setServiceName("puptracker_p2p")
                        .setServiceSpecificInfo(localPeerId.takeLast(16).toByteArray(StandardCharsets.UTF_8))
                        .build()
                    s.publish(cfg, object : DiscoverySessionCallback() {
                        override fun onPublishStarted(session: PublishDiscoverySession) {
                            pubSession = session
                            active = true
                            detail = "Wi-Fi Aware NAN active"
                        }
                        override fun onMessageReceived(peerHandle: PeerHandle, message: ByteArray) {
                            peerCount++
                        }
                    }, null)
                }
                override fun onAttachFailed() {
                    active = false
                    detail = "Wi-Fi Aware attach failed"
                }
            }, null)
        } catch (e: Exception) {
            detail = e.message ?: "Wi-Fi Aware unavailable"
        }
    }

    override fun stop() {
        if (Build.VERSION.SDK_INT >= 26) {
            runCatching { pubSession?.close() }
            runCatching { session?.close() }
        }
        pubSession = null
        session = null
        active = false
    }

    override fun status(): TransportStatus {
        val missing = missingPermission()
        val mgrAvailable = if (Build.VERSION.SDK_INT >= 26 && hasFeature) {
            (app.getSystemService(Context.WIFI_AWARE_SERVICE) as? WifiAwareManager)?.isAvailable == true
        } else false
        return TransportStatus(
            type = type,
            label = type.label,
            supported = hasFeature,
            available = hasFeature && mgrAvailable && missing == null,
            active = active,
            permissionMissing = missing,
            peerCount = peerCount,
            detail = if (!hasFeature) "No Wi-Fi Aware chip" else if (missing != null) "Grant Nearby Wi-Fi permission" else detail
        )
    }

    override fun sendPayload(peer: DiscoveredPeer, bytes: ByteArray): Boolean = false
}
