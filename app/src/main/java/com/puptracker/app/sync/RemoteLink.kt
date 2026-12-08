package com.puptracker.app.sync

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.regex.Pattern
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Internet sync between two paired phones without a server.
 */
object RemoteLink {
    const val PUNCH_PORT = 47393
    const val KNOCK_LEN = 1 + SyncCrypto.NONCE_BYTES + 1 + 32
    const val OK_LEN = 5 + 32
    const val FLAG_CLIENT: Byte = 1
    const val MAX_EXCHANGES = 64
    const val CODE_PREFIX = "PUPC1."
    const val MAX_RELAYS = 3

    const val ROLE_NONE = 0
    const val ROLE_CLIENT = 1
    const val ROLE_HOST = 2

    private val KNOCK_LABEL = "PUPK1".toByteArray(StandardCharsets.US_ASCII)
    private val OK_LABEL = "PUPK2".toByteArray(StandardCharsets.US_ASCII)
    private val OK_MAGIC = "PUPOK".toByteArray(StandardCharsets.US_ASCII)
    private val CODE_AAD = "PUPC1".toByteArray(StandardCharsets.US_ASCII)
    private val IPV4: Pattern = Pattern.compile("^(25[0-5]|2[0-4]\\d|1?\\d?\\d)(\\.(25[0-5]|2[0-4]\\d|1?\\d?\\d)){3}$")
    private val IPV6: Pattern = Pattern.compile("^[0-9a-fA-F:]{2,39}$")
    private val HOSTNAME: Pattern = Pattern.compile("^(?=.{1,253}$)[A-Za-z0-9]([A-Za-z0-9-]{0,62}[A-Za-z0-9])?(\\.[A-Za-z0-9]([A-Za-z0-9-]{0,62}[A-Za-z0-9])?)*$")
    private const val B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    class Knock(val nonce: ByteArray, val flags: Byte) {
        fun wantsClient(): Boolean = (flags.toInt() and FLAG_CLIENT.toInt()) != 0
    }

    @JvmStatic
    @Throws(GeneralSecurityException::class)
    fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        for (p in parts) mac.update(p)
        return mac.doFinal()
    }

    private val OWN = ReplayCache(256)

    @JvmStatic
    fun isOwn(nonce: ByteArray): Boolean = OWN.contains(nonce)

    @JvmStatic
    @Throws(GeneralSecurityException::class)
    fun knock(key: ByteArray, flags: Byte, random: SecureRandom): ByteArray =
        knockWith(SyncProtocol.TYPE_KNOCK, KNOCK_LABEL, key, flags, random)

    @JvmStatic
    @Throws(GeneralSecurityException::class)
    fun knockWith(
        type: Byte,
        label: ByteArray,
        key: ByteArray,
        flags: Byte,
        random: SecureRandom
    ): ByteArray {
        val nonce = SyncCrypto.randomBytes(random, SyncCrypto.NONCE_BYTES)
        OWN.add(nonce)
        val f = byteArrayOf(flags)
        return SyncProtocol.concat(byteArrayOf(type), nonce, f, hmac(key, label, nonce, f))
    }

    @JvmStatic
    fun verifyKnock(key: ByteArray?, frame: ByteArray?): Knock? =
        verifyWith(SyncProtocol.TYPE_KNOCK, KNOCK_LABEL, key, frame)

    @JvmStatic
    fun verifyInviteKnock(secret: ByteArray?, frame: ByteArray?): Knock? =
        verifyWith(SyncProtocol.TYPE_INVITE, RemotePair.JOIN_LABEL, secret, frame)

    @JvmStatic
    fun verifyWith(type: Byte, label: ByteArray, key: ByteArray?, frame: ByteArray?): Knock? {
        if (key == null || frame == null || frame.size != KNOCK_LEN || frame[0] != type) return null
        val nonce = frame.copyOfRange(1, 1 + SyncCrypto.NONCE_BYTES)
        val f = byteArrayOf(frame[1 + SyncCrypto.NONCE_BYTES])
        return try {
            val want = hmac(key, label, nonce, f)
            if (MessageDigest.isEqual(want, frame.copyOfRange(KNOCK_LEN - 32, KNOCK_LEN))) {
                Knock(nonce, f[0])
            } else {
                null
            }
        } catch (_: GeneralSecurityException) {
            null
        }
    }

    @JvmStatic
    @Throws(GeneralSecurityException::class)
    fun knockOk(key: ByteArray, nonce: ByteArray): ByteArray = okWith(OK_LABEL, key, nonce)

    @JvmStatic
    @Throws(GeneralSecurityException::class)
    fun okWith(label: ByteArray, key: ByteArray, nonce: ByteArray): ByteArray =
        SyncProtocol.concat(OK_MAGIC, hmac(key, label, nonce))

    @JvmStatic
    @Throws(GeneralSecurityException::class)
    fun inviteOk(secret: ByteArray, nonce: ByteArray): ByteArray =
        okWith(RemotePair.JOIN_OK_LABEL, secret, nonce)

    @JvmStatic
    fun verifyKnockOk(key: ByteArray, nonce: ByteArray, frame: ByteArray?): Boolean =
        verifyOk(OK_LABEL, key, nonce, frame)

    @JvmStatic
    fun verifyOk(label: ByteArray, key: ByteArray, nonce: ByteArray, frame: ByteArray?): Boolean {
        if (frame == null || frame.size != OK_LEN) return false
        return try {
            MessageDigest.isEqual(okWith(label, key, nonce), frame)
        } catch (_: GeneralSecurityException) {
            false
        }
    }

    class ReplayCache(private val max: Int) {
        private val seen = object : LinkedHashMap<String, Boolean>(16, 0.75f, false) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
                size > max
        }

        @Synchronized
        fun add(nonce: ByteArray): Boolean = seen.put(hex(nonce), true) == null

        @Synchronized
        fun contains(nonce: ByteArray): Boolean = seen.containsKey(hex(nonce))
    }

    @JvmStatic
    fun hex(b: ByteArray): String {
        val sb = StringBuilder(b.size * 2)
        for (x in b) sb.append(String.format(Locale.ROOT, "%02x", x.toInt() and 0xff))
        return sb.toString()
    }

    @JvmStatic
    @Throws(IOException::class)
    fun readExact(input: InputStream, len: Int): ByteArray {
        val d = DataInputStream(input)
        val n = try {
            d.readInt()
        } catch (_: EOFException) {
            throw SyncProtocol.ProtocolException("connection closed")
        }
        if (n != len) throw SyncProtocol.ProtocolException("unexpected frame")
        val b = ByteArray(n)
        d.readFully(b)
        return b
    }

    @JvmStatic
    @Throws(IOException::class)
    fun readSmall(input: InputStream, max: Int): ByteArray {
        val d = DataInputStream(input)
        val n = try {
            d.readInt()
        } catch (_: EOFException) {
            throw SyncProtocol.ProtocolException("connection closed")
        }
        if (n < 0 || n > max) throw SyncProtocol.ProtocolException("unexpected frame")
        val b = ByteArray(n)
        d.readFully(b)
        return b
    }

    @JvmStatic
    @Throws(IOException::class, GeneralSecurityException::class)
    fun openSession(input: InputStream, out: OutputStream, key: ByteArray, random: SecureRandom) {
        openWith(SyncProtocol.TYPE_KNOCK, KNOCK_LABEL, OK_LABEL, key, input, out, random)
    }

    @JvmStatic
    @Throws(IOException::class, GeneralSecurityException::class)
    fun openInvite(input: InputStream, out: OutputStream, secret: ByteArray, random: SecureRandom) {
        openWith(SyncProtocol.TYPE_INVITE, RemotePair.JOIN_LABEL, RemotePair.JOIN_OK_LABEL, secret, input, out, random)
    }

    @Throws(IOException::class, GeneralSecurityException::class)
    private fun openWith(
        type: Byte,
        label: ByteArray,
        okLabel: ByteArray,
        key: ByteArray,
        input: InputStream,
        out: OutputStream,
        random: SecureRandom
    ) {
        val k = knockWith(type, label, key, FLAG_CLIENT, random)
        SyncProtocol.writeFrame(out, k)
        val nonce = k.copyOfRange(1, 1 + SyncCrypto.NONCE_BYTES)
        var f = readSmall(input, 64)
        if (f.size == SyncProtocol.MAGIC.size + SyncCrypto.NONCE_BYTES &&
            f.copyOf(SyncProtocol.MAGIC.size).contentEquals(SyncProtocol.MAGIC)
        ) {
            f = readSmall(input, 64)
        }
        if (!verifyOk(okLabel, key, nonce, f)) {
            throw SyncProtocol.ProtocolException("partner didn't prove the key")
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun serveSession(
        input: InputStream,
        out: OutputStream,
        key: ByteArray,
        knockNonce: ByteArray,
        host: SyncProtocol.Host,
        random: SecureRandom,
        pbkdf2Iterations: Int
    ): Int {
        SyncProtocol.writeFrame(out, knockOk(key, knockNonce))
        return serveLoop(input, out, host, random, pbkdf2Iterations)
    }

    @JvmStatic
    fun serveLoop(
        input: InputStream,
        out: OutputStream,
        host: SyncProtocol.Host,
        random: SecureRandom,
        pbkdf2Iterations: Int
    ): Int {
        val noPairing = SessionHost(host)
        var n = 0
        while (n < MAX_EXCHANGES) {
            try {
                SyncProtocol.serve(input, out, noPairing, random, pbkdf2Iterations)
                n++
            } catch (_: Exception) {
                break
            }
        }
        return n
    }

    private class SessionHost(private val h: SyncProtocol.Host) : SyncProtocol.Host {
        override fun pairingCode(): String? = null
        override fun sharedKey(): ByteArray? = h.sharedKey()
        override fun sharedKeys(): Array<ByteArray?> = h.sharedKeys()
        override fun usePeer(index: Int) = h.usePeer(index)
        override fun onPairingFailure() {}
        override fun onPaired(key: ByteArray, clientInfoJson: String): String =
            throw SyncProtocol.ProtocolException("not pairing")
        override fun onSync(payloadJson: String): String = h.onSync(payloadJson)
        override fun onMedia(id: String): ByteArray? = h.onMedia(id)
        override fun onKnock(frame: ByteArray): Boolean = false
        override fun onAddresses(info: String): String = h.onAddresses(info)
    }

    @JvmStatic
    @Throws(IOException::class, GeneralSecurityException::class)
    fun negotiate(
        input: InputStream,
        out: OutputStream,
        key: ByteArray,
        wantClient: Boolean,
        replay: ReplayCache?,
        random: SecureRandom
    ): Int {
        val mine = knock(key, if (wantClient) FLAG_CLIENT else 0, random)
        SyncProtocol.writeFrame(out, mine)
        val theirs = verifyKnock(key, readExact(input, KNOCK_LEN))
        if (theirs == null || (replay != null && !replay.add(theirs.nonce))) {
            throw SyncProtocol.ProtocolException("bad knock")
        }
        val myNonce = mine.copyOfRange(1, 1 + SyncCrypto.NONCE_BYTES)
        if (myNonce.contentEquals(theirs.nonce)) {
            throw SyncProtocol.ProtocolException("connected to ourselves")
        }
        if (!wantClient && !theirs.wantsClient()) return ROLE_NONE
        if (wantClient != theirs.wantsClient()) return if (wantClient) ROLE_CLIENT else ROLE_HOST
        return if (compareUnsigned(myNonce, theirs.nonce) > 0) ROLE_CLIENT else ROLE_HOST
    }

    @JvmStatic
    fun compareUnsigned(a: ByteArray, b: ByteArray): Int {
        val minLen = minOf(a.size, b.size)
        for (i in 0 until minLen) {
            val x = a[i].toInt() and 0xff
            val y = b[i].toInt() and 0xff
            if (x != y) return x - y
        }
        return a.size - b.size
    }

    @JvmStatic
    fun punch(
        local: InetAddress,
        localPort: Int,
        remote: InetAddress,
        remotePort: Int,
        deadlineMs: Long,
        stop: AtomicBoolean
    ): Socket? {
        while (!stop.get()) {
            val left = deadlineMs - System.currentTimeMillis()
            if (left < 300) return null
            val s = Socket()
            try {
                s.reuseAddress = true
                s.bind(InetSocketAddress(local, localPort))
                s.connect(InetSocketAddress(remote, remotePort), minOf(left, 4000L).toInt())
                if (stop.get()) {
                    closeQuietly(s)
                    return null
                }
                return s
            } catch (_: IOException) {
                closeQuietly(s)
                try {
                    Thread.sleep(250)
                } catch (_: InterruptedException) {
                    return null
                }
            }
        }
        return null
    }

    @JvmStatic
    fun closeQuietly(s: Socket?) {
        try {
            s?.close()
        } catch (_: IOException) {
        }
    }

    fun interface Check {
        fun ok(s: Socket): Boolean
    }

    @JvmStatic
    fun connectFirst(targets: List<InetSocketAddress>, timeoutMs: Int, check: Check): Socket? {
        if (targets.isEmpty()) return null
        val opened = LinkedBlockingQueue<Any>()
        val done = AtomicBoolean()
        val none = Any()
        val lock = Any()
        for (t in targets) {
            Thread({
                var s: Socket? = Socket()
                try {
                    s!!.connect(t, timeoutMs)
                } catch (_: IOException) {
                    closeQuietly(s)
                    s = null
                }
                synchronized(lock) {
                    if (s != null && done.get()) {
                        closeQuietly(s)
                        s = null
                    }
                    opened.add(s ?: none)
                }
            }, "pup-sync-connect").apply { isDaemon = true; start() }
        }
        var winner: Socket? = null
        try {
            val until = System.currentTimeMillis() + timeoutMs + 1000
            for (left in targets.size downTo 1) {
                if (winner != null) break
                val wait = until - System.currentTimeMillis()
                if (wait <= 0) break
                val o = opened.poll(wait, TimeUnit.MILLISECONDS) ?: break
                if (o === none) continue
                val s = o as Socket
                if (check.ok(s)) winner = s else closeQuietly(s)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            synchronized(lock) {
                done.set(true)
                while (true) {
                    val o = opened.poll() ?: break
                    if (o is Socket && o !== winner) closeQuietly(o)
                }
            }
        }
        return winner
    }

    class Info {
        var port: Int = 0
        var punchPort: Int = PUNCH_PORT
        var udpPort: Int = 0
        val addrs: MutableList<String> = ArrayList()
        val relays: MutableList<String> = ArrayList()
        var endpoint: String = ""
        var at: Long = 0

        fun samePlaces(o: Info?): Boolean =
            o != null &&
                port == o.port &&
                punchPort == o.punchPort &&
                udpPort == o.udpPort &&
                addrs == o.addrs &&
                relays == o.relays &&
                endpoint == o.endpoint

        fun isEmpty(): Boolean = addrs.isEmpty() && endpoint.isEmpty() && relays.isEmpty()
    }

    @JvmStatic
    fun format(i: Info): String {
        val sb = StringBuilder("PUPA1\n")
        sb.append("port ").append(i.port).append('\n')
        sb.append("punch ").append(i.punchPort).append('\n')
        if (i.udpPort > 0) sb.append("udp ").append(i.udpPort).append('\n')
        for (a in i.addrs) sb.append("addr ").append(a).append('\n')
        if (i.endpoint.isNotEmpty()) sb.append("endpoint ").append(i.endpoint).append('\n')
        for (r in i.relays) sb.append("relay ").append(r).append('\n')
        sb.append("at ").append(i.at).append('\n')
        return sb.toString()
    }

    @JvmStatic
    fun parse(text: String?, allowPrivate: Boolean): Info? {
        if (text == null || text.length > 2000 || !text.startsWith("PUPA1\n")) return null
        val i = Info()
        i.port = 0
        for (line in text.split('\n')) {
            val sp = line.indexOf(' ')
            if (sp < 0) continue
            val k = line.substring(0, sp)
            val v = line.substring(sp + 1).trim()
            try {
                when (k) {
                    "port" -> i.port = v.toInt()
                    "punch" -> i.punchPort = v.toInt()
                    "udp" -> {
                        val u = v.toInt()
                        i.udpPort = if (u in 1024..65535) u else 0
                    }
                    "addr" -> {
                        val a = literal(v)
                        val ha = a?.hostAddress
                        if (a != null && ha != null &&
                            (isGlobal(a) || (allowPrivate && !a.isLoopbackAddress)) &&
                            i.addrs.size < 8 && !i.addrs.contains(ha)
                        ) {
                            i.addrs.add(ha)
                        }
                    }
                    "endpoint" -> if (parseEndpoint(v, 1) != null) i.endpoint = v
                    "relay" -> {
                        val r = relayAddress(v)
                        if (r != null && i.relays.size < MAX_RELAYS && !i.relays.contains(r)) {
                            i.relays.add(r)
                        }
                    }
                    "at" -> i.at = v.toLong()
                }
            } catch (_: NumberFormatException) {
            }
        }
        return if (i.port in 1024..65535 && i.punchPort in 1024..65535) i else null
    }

    @JvmStatic
    fun relayAddress(v: String?): String? {
        val hp = parseEndpoint(v, RelayLink.DEFAULT_PORT) ?: return null
        val hostPart = if (hp[0].indexOf(':') >= 0) "[${hp[0]}]" else hp[0].lowercase(Locale.ROOT)
        return "$hostPart:${hp[1]}"
    }

    @JvmStatic
    fun literal(s: String?): InetAddress? {
        if (s == null) return null
        val t = s.trim()
        if (!IPV4.matcher(t).matches() && !(IPV6.matcher(t).matches() && t.indexOf(':') >= 0)) return null
        return try {
            InetAddress.getByName(t)
        } catch (_: IOException) {
            null
        }
    }

    @JvmStatic
    fun parseEndpoint(v: String?, defaultPort: Int): Array<String>? {
        if (v == null) return null
        val t = v.trim()
        if (t.isEmpty() || t.length > 260) return null
        val host: String
        var port: String? = null
        if (t.startsWith("[")) {
            val end = t.indexOf(']')
            if (end < 0) return null
            host = t.substring(1, end)
            val rest = t.substring(end + 1)
            if (rest.isNotEmpty()) {
                if (!rest.startsWith(":")) return null
                port = rest.substring(1)
            }
            val lit = literal(host)
            if (lit !is Inet6Address) return null
        } else if (t.indexOf(':') != t.lastIndexOf(':')) {
            host = t
            if (literal(host) == null) return null
        } else {
            val c = t.indexOf(':')
            host = if (c < 0) t else t.substring(0, c)
            if (c >= 0) port = t.substring(c + 1)
            if (!IPV4.matcher(host).matches() && !HOSTNAME.matcher(host).matches()) return null
            if (host.matches(Regex("^[0-9.]+$")) && !IPV4.matcher(host).matches()) return null
        }
        var p = defaultPort
        if (port != null) {
            if (!port.matches(Regex("^\\d{1,5}$"))) return null
            p = port.toInt()
        }
        if (p < 1 || p > 65535) return null
        return arrayOf(host, p.toString())
    }

    @JvmStatic
    fun isGlobal(a: InetAddress?): Boolean {
        if (a == null || a.isLoopbackAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress || a.isAnyLocalAddress) {
            return false
        }
        val b = a.address
        if (a is Inet6Address) return (b[0].toInt() and 0xe0) == 0x20
        if (a !is Inet4Address) return false
        val x = b[0].toInt() and 0xff
        val y = b[1].toInt() and 0xff
        val z = b[2].toInt() and 0xff
        if (x == 0 || x >= 224) return false
        if (x == 100 && (y and 0xc0) == 64) return false
        if (x == 192 && y == 0 && (z == 0 || z == 2)) return false
        if (x == 198 && (y == 18 || y == 19 || y == 51)) return false
        if (x == 203 && y == 0 && z == 113) return false
        return true
    }

    @JvmStatic
    @Throws(GeneralSecurityException::class)
    fun encodeCode(key: ByteArray, infoText: String, random: SecureRandom): String =
        CODE_PREFIX + b64(SyncCrypto.encrypt(key, infoText.toByteArray(StandardCharsets.UTF_8), CODE_AAD, random))

    @JvmStatic
    fun decodeCode(key: ByteArray, text: String?): String? {
        if (text == null) return null
        val at = text.indexOf(CODE_PREFIX)
        if (at < 0) return null
        var end = at + CODE_PREFIX.length
        while (end < text.length && isB64(text[end])) end++
        val blob = unb64(text.substring(at + CODE_PREFIX.length, end)) ?: return null
        return try {
            String(SyncCrypto.decrypt(key, blob, CODE_AAD), StandardCharsets.UTF_8)
        } catch (_: GeneralSecurityException) {
            null
        }
    }

    private fun isB64(c: Char): Boolean = B64.indexOf(c) >= 0

    @JvmStatic
    fun b64(b: ByteArray): String {
        val sb = StringBuilder()
        var i = 0
        while (i + 2 < b.size) {
            val v = ((b[i].toInt() and 0xff) shl 16) or ((b[i + 1].toInt() and 0xff) shl 8) or (b[i + 2].toInt() and 0xff)
            sb.append(B64[v shr 18]).append(B64[(v shr 12) and 63]).append(B64[(v shr 6) and 63]).append(B64[v and 63])
            i += 3
        }
        if (b.size - i == 1) {
            val v = (b[i].toInt() and 0xff) shl 16
            sb.append(B64[v shr 18]).append(B64[(v shr 12) and 63])
        } else if (b.size - i == 2) {
            val v = ((b[i].toInt() and 0xff) shl 16) or ((b[i + 1].toInt() and 0xff) shl 8)
            sb.append(B64[v shr 18]).append(B64[(v shr 12) and 63]).append(B64[(v shr 6) and 63])
        }
        return sb.toString()
    }

    @JvmStatic
    fun unb64(s: String): ByteArray? {
        if (s.length % 4 == 1 || s.length > 4000) return null
        val out = ByteArray(s.length * 3 / 4)
        var o = 0
        var buf = 0
        var bits = 0
        for (i in s.indices) {
            val v = B64.indexOf(s[i])
            if (v < 0) return null
            buf = (buf shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out[o++] = (buf shr bits).toByte()
                buf = buf and ((1 shl bits) - 1)
            }
        }
        return out.copyOf(o)
    }
}
