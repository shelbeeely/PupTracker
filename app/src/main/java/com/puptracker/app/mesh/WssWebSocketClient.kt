package com.puptracker.app.mesh

import com.puptracker.app.crdt.Base64Compat
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Dependency-free RFC 6455 TLS WebSocket (`wss://`) client over [SSLSocketFactory].
 *
 * Works across all carrier NATs and restrictive firewalls using standard outbound port 443
 * with strict TLS certificate + hostname verification and zero cleartext fallback.
 */
class WssWebSocketClient private constructor(
    private val socket: Socket,
    private val input: BufferedInputStream,
    private val output: OutputStream,
    private val random: SecureRandom
) : Closeable {

    private val writeLock = Any()

    @Throws(IOException::class)
    fun sendText(text: String) {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size > MAX_FRAME_BYTES) throw IOException("WebSocket frame too large")
        writeFrame(OPCODE_TEXT, bytes)
    }

    @Throws(IOException::class)
    fun readText(maxMessagesTimeoutMs: Int = 5000): String? {
        socket.soTimeout = maxMessagesTimeoutMs
        val assembled = ByteArrayOutputStream()
        var readingContinuation = false
        while (true) {
            val b0 = input.read()
            if (b0 < 0) return null
            val b1 = input.read()
            if (b1 < 0) return null

            val fin = (b0 and 0x80) != 0
            val opcode = b0 and 0x0F
            val masked = (b1 and 0x80) != 0
            if (masked) throw IOException("Unexpected masked server frame")

            var len = (b1 and 0x7F).toLong()
            if (len == 126L) {
                val hi = input.read()
                val lo = input.read()
                if (hi < 0 || lo < 0) throw EOFException()
                len = ((hi shl 8) or lo).toLong()
            } else if (len == 127L) {
                var acc = 0L
                for (i in 0 until 8) {
                    val v = input.read()
                    if (v < 0) throw EOFException()
                    acc = (acc shl 8) or v.toLong()
                }
                len = acc
            }
            if (len < 0 || len > MAX_FRAME_BYTES || assembled.size() + len > MAX_FRAME_BYTES) {
                throw IOException("WebSocket payload exceeds limit")
            }

            val payload = ByteArray(len.toInt())
            readFully(input, payload)

            when (opcode) {
                OPCODE_PING -> writeFrame(OPCODE_PONG, payload)
                OPCODE_PONG -> Unit
                OPCODE_CLOSE -> return null
                OPCODE_TEXT -> {
                    assembled.write(payload)
                    if (fin) return assembled.toString(StandardCharsets.UTF_8.name())
                    readingContinuation = true
                }
                OPCODE_CONTINUATION -> {
                    if (!readingContinuation) throw IOException("Unexpected continuation frame")
                    assembled.write(payload)
                    if (fin) return assembled.toString(StandardCharsets.UTF_8.name())
                }
                else -> throw IOException("Unsupported opcode $opcode")
            }
        }
    }

    @Throws(IOException::class)
    private fun writeFrame(opcode: Int, payload: ByteArray) {
        synchronized(writeLock) {
            val mask = ByteArray(4).also { random.nextBytes(it) }
            val out = ByteArrayOutputStream(14 + payload.size)
            out.write(0x80 or (opcode and 0x0F))
            when {
                payload.size <= 125 -> out.write(0x80 or payload.size)
                payload.size <= 65_535 -> {
                    out.write(0x80 or 126)
                    out.write((payload.size ushr 8) and 0xFF)
                    out.write(payload.size and 0xFF)
                }
                else -> {
                    out.write(0x80 or 127)
                    val len64 = payload.size.toLong()
                    for (shift in 56 downTo 0 step 8) {
                        out.write(((len64 ushr shift) and 0xFF).toInt())
                    }
                }
            }
            out.write(mask)
            val maskedPayload = ByteArray(payload.size)
            for (i in payload.indices) {
                maskedPayload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
            }
            out.write(maskedPayload)
            output.write(out.toByteArray())
            output.flush()
        }
    }

    override fun close() {
        try {
            writeFrame(OPCODE_CLOSE, ByteArray(0))
        } catch (_: Exception) {
        }
        try {
            socket.close()
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val OPCODE_CONTINUATION = 0x0
        private const val OPCODE_TEXT = 0x1
        private const val OPCODE_CLOSE = 0x8
        private const val OPCODE_PING = 0x9
        private const val OPCODE_PONG = 0xA
        const val MAX_FRAME_BYTES = 256 * 1024
        private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

        data class ValidatedWssUri(
            val uri: URI,
            val host: String,
            val port: Int,
            val pathAndQuery: String,
            val normalizedUrl: String
        )

        fun validateRelayUrl(raw: String, allowLoopback: Boolean = false): ValidatedWssUri? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.length > 256 || trimmed.any { it.isWhitespace() || it.code < 0x20 }) {
                return null
            }
            val uri = try { URI(trimmed) } catch (_: Exception) { return null }
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
            if (scheme != "wss" && !(allowLoopback && scheme == "ws")) return null
            if (!uri.rawUserInfo.isNullOrEmpty()) return null
            val host = uri.host?.trim()?.lowercase(Locale.ROOT) ?: return null
            if (host.isEmpty() || host.contains('@') || host.contains('/')) return null
            val port = if (uri.port > 0) uri.port else if (scheme == "wss") 443 else 80
            if (port !in 1..65535) return null
            val rawPath = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
            val pathAndQuery = buildString {
                append(rawPath)
                if (!uri.rawQuery.isNullOrEmpty()) append('?').append(uri.rawQuery)
            }
            val normalized = if ((scheme == "wss" && port == 443) || (scheme == "ws" && port == 80)) {
                "$scheme://$host${if (rawPath == "/" && uri.rawQuery.isNullOrEmpty()) "" else pathAndQuery}"
            } else {
                "$scheme://$host:$port${if (rawPath == "/" && uri.rawQuery.isNullOrEmpty()) "" else pathAndQuery}"
            }
            return ValidatedWssUri(uri, host, port, pathAndQuery, normalized)
        }

        internal fun isPublicRelayAddress(addr: InetAddress): Boolean {
            if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress ||
                addr.isSiteLocalAddress || addr.isMulticastAddress
            ) {
                return false
            }
            if (addr is Inet4Address) {
                val b = addr.address
                val first = b[0].toInt() and 0xFF
                val second = b[1].toInt() and 0xFF
                if (first == 0 || first == 127 || first == 10) return false
                if (first == 100 && second in 64..127) return false // Carrier CGNAT 100.64.0.0/10
                if (first == 169 && second == 254) return false
                if (first == 172 && second in 16..31) return false
                if (first == 192 && second == 168) return false
                if (first == 198 && (second == 18 || second == 19)) return false
            }
            return true
        }

        @Throws(IOException::class)
        fun connect(
            rawUrl: String,
            timeoutMs: Int = 5000,
            allowLoopback: Boolean = false,
            sslSocketFactory: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
            random: SecureRandom = SecureRandom()
        ): WssWebSocketClient {
            val target = validateRelayUrl(rawUrl, allowLoopback)
                ?: throw IOException("Invalid relay URL (must use wss://)")

            val resolved = InetAddress.getAllByName(target.host)
                .firstOrNull { allowLoopback || isPublicRelayAddress(it) }
                ?: throw IOException("Relay host resolves to disallowed private/local address")

            val socket: Socket = if (target.uri.scheme.equals("wss", ignoreCase = true)) {
                val rawSock = Socket()
                rawSock.connect(InetSocketAddress(resolved, target.port), timeoutMs)
                rawSock.soTimeout = timeoutMs
                val sslSock = sslSocketFactory.createSocket(rawSock, target.host, target.port, true) as SSLSocket
                try {
                    val params = sslSock.sslParameters
                    params.serverNames = listOf(SNIHostName(target.host))
                    sslSock.sslParameters = params
                } catch (_: Exception) {
                }
                sslSock.startHandshake()
                val verifier = HttpsURLConnection.getDefaultHostnameVerifier()
                if (!verifier.verify(target.host, sslSock.session)) {
                    sslSock.close()
                    throw IOException("TLS hostname verification failed")
                }
                sslSock
            } else {
                Socket().apply {
                    connect(InetSocketAddress(resolved, target.port), timeoutMs)
                    soTimeout = timeoutMs
                }
            }

            return try {
                val keyBytes = ByteArray(16).also { random.nextBytes(it) }
                val wsKey = Base64Compat.encodeStdPadded(keyBytes)
                val hostHeader = if ((target.uri.scheme == "wss" && target.port == 443) || (target.uri.scheme == "ws" && target.port == 80)) {
                    target.host
                } else {
                    "${target.host}:${target.port}"
                }
                val req = buildString {
                    append("GET ").append(target.pathAndQuery).append(" HTTP/1.1\r\n")
                    append("Host: ").append(hostHeader).append("\r\n")
                    append("Upgrade: websocket\r\n")
                    append("Connection: Upgrade\r\n")
                    append("Sec-WebSocket-Key: ").append(wsKey).append("\r\n")
                    append("Sec-WebSocket-Version: 13\r\n")
                    append("User-Agent: PupTracker/1.0\r\n")
                    append("\r\n")
                }
                val out = socket.getOutputStream()
                out.write(req.toByteArray(StandardCharsets.US_ASCII))
                out.flush()

                val input = BufferedInputStream(socket.getInputStream())
                val statusLine = readHttpLine(input)
                if (!statusLine.startsWith("HTTP/1.1 101") && !statusLine.startsWith("HTTP/1.0 101")) {
                    throw IOException("Relay rejected WebSocket upgrade")
                }
                var acceptSeen: String? = null
                while (true) {
                    val line = readHttpLine(input)
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val name = line.substring(0, colon).trim().lowercase(Locale.ROOT)
                        val value = line.substring(colon + 1).trim()
                        if (name == "sec-websocket-accept") acceptSeen = value
                    }
                }
                val expectedAccept = Base64Compat.encodeStdPadded(
                    MessageDigest.getInstance("SHA-1")
                        .digest((wsKey + WS_GUID).toByteArray(StandardCharsets.US_ASCII))
                )
                if (acceptSeen != expectedAccept) {
                    throw IOException("Invalid Sec-WebSocket-Accept from relay")
                }
                WssWebSocketClient(socket, input, out, random)
            } catch (e: IOException) {
                try { socket.close() } catch (_: Exception) {}
                throw e
            }
        }

        @Throws(IOException::class)
        private fun readHttpLine(input: InputStream): String {
            val buf = ByteArrayOutputStream(128)
            var prev = -1
            while (buf.size() < 4096) {
                val b = input.read()
                if (b < 0) throw EOFException("Unexpected EOF during handshake")
                if (b == '\n'.code) {
                    val raw = buf.toByteArray()
                    val end = if (prev == '\r'.code && raw.isNotEmpty()) raw.size - 1 else raw.size
                    return String(raw, 0, end, StandardCharsets.US_ASCII)
                }
                buf.write(b)
                prev = b
            }
            throw IOException("Handshake header line too long")
        }

        @Throws(IOException::class)
        private fun readFully(input: InputStream, dest: ByteArray) {
            var off = 0
            while (off < dest.size) {
                val n = input.read(dest, off, dest.size - off)
                if (n <= 0) throw EOFException("Unexpected EOF reading WebSocket frame")
                off += n
            }
        }
    }
}
