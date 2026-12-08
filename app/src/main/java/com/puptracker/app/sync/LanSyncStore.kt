package com.puptracker.app.sync

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.os.PowerManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.text.TextUtils
import android.util.Base64
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.security.KeyStore
import java.util.Collections
import java.util.regex.Pattern
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Storage, Android Keystore wrapping, network address inspection, and JSON helpers for [LanSync].
 */
internal object LanSyncStore {
    const val PREFS = "pup_sync"
    const val PEERS = "peers"
    const val KEYSTORE_ALIAS = "pup_sync_wrap"
    const val DEFAULT_PORT = 47391
    const val MAX_PEERS = 8

    val ID: Pattern = Pattern.compile("^[A-Za-z0-9_-]{1,64}$")
    val IPV4: Pattern = Pattern.compile("^(25[0-5]|2[0-4]\\d|1?\\d?\\d)(\\.(25[0-5]|2[0-4]\\d|1?\\d?\\d)){3}$")
    private val PEER_KEYS = arrayOf("key", "peerDeviceId", "peerName", "peerRole", "peerHost", "peerInfo", "knownByPartner")

    private const val IFA_F_TEMPORARY = 0x01
    private const val IFA_F_DADFAILED = 0x08
    private const val IFA_F_DEPRECATED = 0x20
    private const val IFA_F_TENTATIVE = 0x40

    fun prefs(ctx: Context): SharedPreferences = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun peerPrefs(ctx: Context, id: String): SharedPreferences = ctx.getSharedPreferences("pup_peer_$id", Context.MODE_PRIVATE)

    fun peers(ctx: Context): MutableList<String> {
        val out = ArrayList<String>()
        for (id in (prefs(ctx).getString(PEERS, "") ?: "").split(',')) {
            if (ID.matcher(id).matches() && !out.contains(id)) out.add(id)
        }
        return out
    }

    fun setPeers(ctx: Context, ids: List<String>) {
        prefs(ctx).edit().putString(PEERS, TextUtils.join(",", ids)).commit()
    }

    fun migrateSinglePeer(ctx: Context) {
        val p = prefs(ctx)
        val id = p.getString("peerDeviceId", "") ?: ""
        if (!p.contains("key") || !ID.matcher(id).matches()) return
        val to = peerPrefs(ctx, id).edit()
        for (k in PEER_KEYS) if (p.contains(k)) to.putString(k, p.getString(k, ""))
        to.putInt("peerPort", p.getInt("peerPort", DEFAULT_PORT))
            .putLong("pairedAt", p.getLong("pairedAt", 0))
            .putLong("lastSync", p.getLong("lastSync", 0))
        if (!to.commit()) return
        val e = p.edit()
        for (k in PEER_KEYS) e.remove(k)
        e.remove("peerPort").remove("pairedAt").remove("lastSync").putString(PEERS, id).commit()
    }

    @Throws(Exception::class)
    private fun wrappingKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore")
        ks.load(null)
        if (ks.containsAlias(KEYSTORE_ALIAS)) return ks.getKey(KEYSTORE_ALIAS, null) as SecretKey
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return kg.generateKey()
    }

    fun wrap(key: ByteArray): String? = try {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, wrappingKey())
        val ct = c.doFinal(key)
        Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP)
    } catch (_: Exception) {
        null
    }

    fun loadKey(ctx: Context, peer: String): ByteArray? {
        val s = peerPrefs(ctx, peer).getString("key", null) ?: return null
        if (s.indexOf(':') < 0) return null
        return try {
            val parts = s.split(":", limit = 2)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, wrappingKey(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
            val k = c.doFinal(Base64.decode(parts[1], Base64.NO_WRAP))
            if (k.size == SyncCrypto.KEY_BYTES) k else null
        } catch (_: Exception) {
            null
        }
    }

    fun deleteWrappingKey() {
        try {
            val ks = KeyStore.getInstance("AndroidKeyStore")
            ks.load(null)
            ks.deleteEntry(KEYSTORE_ALIAS)
        } catch (_: Exception) {
        }
    }

    fun parseAllowedHost(host: String?, allowLoopback: Boolean): InetAddress? {
        if (host == null || !IPV4.matcher(host.trim()).matches()) return null
        return try {
            val a = InetAddress.getByName(host.trim())
            if (isAllowedPeer(a, allowLoopback)) a else null
        } catch (_: IOException) {
            null
        }
    }

    fun isAllowedPeer(a: InetAddress?, allowLoopback: Boolean): Boolean {
        if (a == null) return false
        if (a.isLoopbackAddress) return allowLoopback
        if (a.isSiteLocalAddress || a.isLinkLocalAddress) return true
        if (a is Inet6Address) return (a.address[0].toInt() and 0xfe) == 0xfc
        val b = a.address
        return b.size == 4 && (b[0].toInt() and 0xff) == 100 && (b[1].toInt() and 0xc0) == 64
    }

    fun localAddresses(): List<String> {
        val out = ArrayList<String>()
        try {
            for (ni in Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp || ni.isLoopback) continue
                for (a in Collections.list(ni.inetAddresses)) {
                    val ha = a.hostAddress
                    if (a is Inet4Address && a.isSiteLocalAddress && ha != null) out.add(ha)
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun bare(h: String?): String {
        if (h == null) return ""
        val pct = h.indexOf('%')
        return if (pct >= 0) h.substring(0, pct) else h
    }

    @Suppress("DEPRECATION")
    fun addressFlags(ctx: Context): Map<String, Int> {
        val m = HashMap<String, Int>()
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return m
            for (n in cm.allNetworks) {
                val lp: LinkProperties = cm.getLinkProperties(n) ?: continue
                for (la in lp.linkAddresses) {
                    m[bare(la.address?.hostAddress)] = la.flags
                }
            }
        } catch (_: RuntimeException) {
        }
        return m
    }

    fun internetAddresses(includeLocal: Boolean, flags: Map<String, Int>): List<String> {
        val lasting = ArrayList<String>()
        val temporary = ArrayList<String>()
        val v4 = ArrayList<String>()
        try {
            for (ni in Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp || ni.isLoopback) continue
                for (a in Collections.list(ni.inetAddresses)) {
                    val h = bare(a.hostAddress)
                    if (h.isEmpty()) continue
                    if (a is Inet6Address && RemoteLink.isGlobal(a)) {
                        val fl = flags[h] ?: 0
                        if ((fl and (IFA_F_DEPRECATED or IFA_F_TENTATIVE or IFA_F_DADFAILED)) != 0) continue
                        val to = if ((fl and IFA_F_TEMPORARY) != 0) temporary else lasting
                        if (!to.contains(h)) to.add(h)
                    } else if (a is Inet4Address && (RemoteLink.isGlobal(a) || (includeLocal && a.isSiteLocalAddress))) {
                        if (!v4.contains(h)) v4.add(h)
                    }
                }
            }
        } catch (_: Exception) {
        }
        val out = ArrayList<String>()
        for (h in lasting) if (out.size < 3) out.add(h)
        for (h in temporary) if (out.size < 4) out.add(h)
        for (h in v4) if (out.size < 6) out.add(h)
        return out
    }

    fun parsePeer(json: String?): JSONObject? {
        if (json == null) return null
        return try {
            val o = JSONObject(json)
            val id = o.optString("deviceId", "")
            if (!ID.matcher(id).matches()) return null
            var name = o.optString("name", "Partner").replace(Regex("[\\p{Cntrl}]"), "").trim()
            if (name.isEmpty()) name = "Partner"
            if (name.length > 32) name = name.substring(0, 32)
            var role = o.optString("role", "solo")
            if (role != "solo" && role != "organizer" && role != "participant") role = "solo"
            JSONObject().apply {
                put("deviceId", id)
                put("name", name)
                put("role", role)
            }
        } catch (_: JSONException) {
            null
        }
    }

    fun awake(ctx: Context, tag: String, ms: Long): PowerManager.WakeLock? = try {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PupTracker:$tag")?.apply {
            setReferenceCounted(false)
            acquire(ms)
        }
    } catch (_: RuntimeException) {
        null
    }

    fun release(wl: PowerManager.WakeLock?) {
        if (wl != null) {
            try {
                if (wl.isHeld) wl.release()
            } catch (_: RuntimeException) {
            }
        }
    }
}
