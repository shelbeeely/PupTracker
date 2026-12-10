package com.puptracker.app.mesh

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Multiplexed QUIC-style UDP transport engine with ACKs, DCUtR-style simultaneous UDP hole punching,
 * and reflexive NAT endpoint observation.
 *
 * Uses standard JVM/Android DatagramSocket with a compact binary header:
 * `[magic 4B "PUPQ"][streamId 4B][seq 4B][type 1B][len 2B][payload ...]`
 * Types:
 *   0x01 = DATA (requires ACK)
 *   0x02 = ACK
 *   0x03 = NAT_PROBE_REQ (reflexive endpoint probe)
 *   0x04 = NAT_PROBE_RESP (carries observed "ip:port")
 *   0x05 = DCUTR_PUNCH (hole-punch synchronization frame)
 */
class QuicAndNatEngine(
    private val onDataFrame: (InetSocketAddress, Int, ByteArray) -> Unit
) {
    private val lock = Any()
    private val seqGen = AtomicInteger(1)
    private val pendingAcks = ConcurrentHashMap<String, AckWaiter>()
    private val receiveExec = Executors.newSingleThreadExecutor()
    private val workerExec = ThreadPoolExecutor(
        2,
        4,
        30L,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(64),
        ThreadPoolExecutor.DiscardPolicy()
    )

    private var socket: DatagramSocket? = null
    @Volatile
    private var running = false
    @Volatile
    var natStatus: NatStatus = NatStatus.UNKNOWN
        private set
    @Volatile
    var externalEndpoint: String = ""
        private set
    @Volatile
    var localPort: Int = 0
        private set

    private class AckWaiter {
        @Volatile
        var acked = false
        val lock = Object()
    }

    fun start(preferredPort: Int = 0): Boolean {
        synchronized(lock) {
            if (running && socket != null && socket?.isClosed == false) return true
            return try {
                val sock = try {
                    DatagramSocket(preferredPort).apply { soTimeout = 1000 }
                } catch (_: Exception) {
                    DatagramSocket(0).apply { soTimeout = 1000 }
                }
                socket = sock
                localPort = sock.localPort
                running = true
                receiveExec.execute { receiveLoop(sock) }
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            running = false
            try {
                socket?.close()
            } catch (_: Exception) {
            }
            socket = null
        }
    }

    /**
     * Performs a lightweight reflexive NAT endpoint probe against a cooperating peer or relay
     * (no centralized STUN server required). Also classifies whether responses arrive consistently.
     */
    fun probeNatEndpoint(probeTargets: List<InetSocketAddress>, timeoutMs: Int = 1500): String {
        val sock = socket ?: run {
            if (!start()) return ""
            socket
        } ?: return ""

        val probeId = seqGen.incrementAndGet()
        val observed = LinkedHashMap<String, String>()
        for (target in probeTargets.take(3)) {
            try {
                val frame = encodeFrame(0, probeId, TYPE_NAT_PROBE_REQ, ByteArray(0))
                sock.send(DatagramPacket(frame, frame.size, target))
                val waiter = AckWaiter()
                val key = ackKey(target, probeId)
                pendingAcks[key] = waiter
                synchronized(waiter.lock) {
                    waiter.lock.wait(timeoutMs.toLong())
                }
                pendingAcks.remove(key)
                if (externalEndpoint.isNotEmpty()) {
                    observed[target.toString()] = externalEndpoint
                }
            } catch (_: Exception) {
            }
        }
        natStatus = when {
            observed.isEmpty() -> if (probeTargets.isEmpty()) NatStatus.UNKNOWN else NatStatus.SYMMETRIC_OR_RESTRICTED
            observed.values.distinct().size <= 1 -> NatStatus.OPEN_OR_CONE
            else -> NatStatus.SYMMETRIC_OR_RESTRICTED
        }
        return externalEndpoint
    }

    /**
     * DCUtR-style simultaneous UDP hole punching burst toward candidate peer addresses.
     */
    fun attemptHolePunch(candidates: List<InetSocketAddress>, rounds: Int = 4, delayMs: Long = 120L): InetSocketAddress? {
        val sock = socket ?: return null
        for (round in 0 until rounds) {
            for (addr in candidates) {
                val seq = seqGen.incrementAndGet()
                val frame = encodeFrame(0, seq, TYPE_DCUTR_PUNCH, ByteArray(0))
                val key = ackKey(addr, seq)
                val waiter = AckWaiter()
                pendingAcks[key] = waiter
                try {
                    sock.send(DatagramPacket(frame, frame.size, addr))
                    synchronized(waiter.lock) {
                        waiter.lock.wait(delayMs)
                    }
                    if (waiter.acked) {
                        pendingAcks.remove(key)
                        return addr
                    }
                } catch (_: Exception) {
                } finally {
                    pendingAcks.remove(key)
                }
            }
        }
        return null
    }

    /**
     * Multi-socket birthday-paradox & sequential port-offset UDP punch burst for symmetric NATs.
     * Opens a bounded pool of temporary sockets, sprays staggered `TYPE_DCUTR_PUNCH` frames around
     * [basePort], and checks if any probe receives an immediate peer ACK.
     */
    fun attemptMultiPortPunch(
        targetIp: InetAddress,
        basePort: Int,
        burstSocketCount: Int = 12,
        windowSpread: Int = 10,
        delayMs: Long = 35L
    ): InetSocketAddress? {
        if (basePort !in 1024..65535) return null
        val sockets = ArrayList<DatagramSocket>(burstSocketCount)
        try {
            repeat(burstSocketCount.coerceIn(2, 24)) {
                runCatching {
                    sockets.add(DatagramSocket(0).apply { soTimeout = delayMs.toInt().coerceAtLeast(25) })
                }
            }
            if (sockets.isEmpty()) return null
            val candidatePorts = buildList {
                add(basePort)
                for (delta in 1..windowSpread.coerceIn(1, 24)) {
                    if (basePort + delta <= 65535) add(basePort + delta)
                    if (basePort - delta >= 1024) add(basePort - delta)
                }
            }
            val recvBuf = ByteArray(512)
            for (sock in sockets) {
                for (port in candidatePorts) {
                    val seq = seqGen.incrementAndGet()
                    val frame = encodeFrame(0, seq, TYPE_DCUTR_PUNCH, ByteArray(0))
                    val dest = InetSocketAddress(targetIp, port)
                    runCatching { sock.send(DatagramPacket(frame, frame.size, dest)) }
                }
            }
            for (sock in sockets) {
                val pkt = DatagramPacket(recvBuf, recvBuf.size)
                val received = runCatching {
                    sock.receive(pkt)
                    true
                }.getOrDefault(false)
                if (received && pkt.length >= HEADER_LEN) {
                    val decoded = decodeFrame(pkt.data.copyOfRange(0, pkt.length))
                    if (decoded != null && (decoded.type == TYPE_ACK || decoded.type == TYPE_DCUTR_PUNCH)) {
                        return InetSocketAddress(pkt.address, pkt.port)
                    }
                }
            }
            return null
        } catch (_: Exception) {
            return null
        } finally {
            sockets.forEach { runCatching { it.close() } }
        }
    }

    /**
     * Sends a reliable multiplexed stream packet over UDP and waits for an ACK with up to [maxRetries].
     */
    fun sendReliable(
        target: InetSocketAddress,
        streamId: Int,
        payload: ByteArray,
        timeoutMs: Long = 1800L,
        maxRetries: Int = 2
    ): Boolean {
        val sock = socket ?: return false
        if (payload.size > MAX_DGRAM_PAYLOAD) return false
        val seq = seqGen.incrementAndGet()
        val frame = encodeFrame(streamId, seq, TYPE_DATA, payload)
        val key = ackKey(target, seq)
        val waiter = AckWaiter()
        pendingAcks[key] = waiter
        try {
            repeat(maxRetries + 1) {
                sock.send(DatagramPacket(frame, frame.size, target))
                synchronized(waiter.lock) {
                    waiter.lock.wait(timeoutMs)
                }
                if (waiter.acked) return true
            }
            return false
        } catch (_: Exception) {
            return false
        } finally {
            pendingAcks.remove(key)
        }
    }

    private fun receiveLoop(sock: DatagramSocket) {
        val buf = ByteArray(65_507)
        while (running && !sock.isClosed) {
            try {
                val pkt = DatagramPacket(buf, buf.size)
                sock.receive(pkt)
                val data = pkt.data.copyOfRange(0, pkt.length)
                val parsed = decodeFrame(data) ?: continue
                val sender = InetSocketAddress(pkt.address, pkt.port)
                when (parsed.type) {
                    TYPE_DATA -> {
                        val ack = encodeFrame(parsed.streamId, parsed.seq, TYPE_ACK, ByteArray(0))
                        sock.send(DatagramPacket(ack, ack.size, sender))
                        workerExec.execute { onDataFrame(sender, parsed.streamId, parsed.payload) }
                    }
                    TYPE_ACK -> {
                        completeAck(sender, parsed.seq)
                    }
                    TYPE_NAT_PROBE_REQ -> {
                        val reflected = "${pkt.address.hostAddress}:${pkt.port}".toByteArray(StandardCharsets.UTF_8)
                        val resp = encodeFrame(0, parsed.seq, TYPE_NAT_PROBE_RESP, reflected)
                        sock.send(DatagramPacket(resp, resp.size, sender))
                    }
                    TYPE_NAT_PROBE_RESP -> {
                        val key = ackKey(sender, parsed.seq)
                        if (pendingAcks.containsKey(key)) {
                            val ep = String(parsed.payload, StandardCharsets.UTF_8).trim()
                            if (ep.isNotEmpty() && parseNumericHostPort(ep) != null) {
                                externalEndpoint = ep
                                natStatus = NatStatus.OPEN_OR_CONE
                            }
                            completeAck(sender, parsed.seq)
                        }
                    }
                    TYPE_DCUTR_PUNCH -> {
                        val ack = encodeFrame(0, parsed.seq, TYPE_ACK, ByteArray(0))
                        sock.send(DatagramPacket(ack, ack.size, sender))
                        completeAck(sender, parsed.seq)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun completeAck(sender: InetSocketAddress, seq: Int) {
        val waiter = pendingAcks[ackKey(sender, seq)] ?: return
        waiter.acked = true
        synchronized(waiter.lock) {
            waiter.lock.notifyAll()
        }
    }

    private fun ackKey(addr: InetSocketAddress, seq: Int): String =
        "${addr.address?.hostAddress ?: addr.hostString}:${addr.port}#$seq"

    fun shutdown() {
        stop()
        receiveExec.shutdownNow()
        workerExec.shutdownNow()
        try {
            receiveExec.awaitTermination(300, TimeUnit.MILLISECONDS)
            workerExec.awaitTermination(300, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
        }
    }

    data class Frame(val streamId: Int, val seq: Int, val type: Byte, val payload: ByteArray)

    companion object {
        private val MAGIC = byteArrayOf('P'.code.toByte(), 'U'.code.toByte(), 'P'.code.toByte(), 'Q'.code.toByte())
        const val HEADER_LEN = 15
        const val MAX_DGRAM_PAYLOAD = 32_768
        const val TYPE_DATA: Byte = 1
        const val TYPE_ACK: Byte = 2
        const val TYPE_NAT_PROBE_REQ: Byte = 3
        const val TYPE_NAT_PROBE_RESP: Byte = 4
        const val TYPE_DCUTR_PUNCH: Byte = 5

        fun encodeFrame(streamId: Int, seq: Int, type: Byte, payload: ByteArray): ByteArray {
            val bb = ByteBuffer.allocate(HEADER_LEN + payload.size)
            bb.put(MAGIC)
            bb.putInt(streamId)
            bb.putInt(seq)
            bb.put(type)
            bb.putShort(payload.size.toShort())
            bb.put(payload)
            return bb.array()
        }

        fun decodeFrame(raw: ByteArray): Frame? {
            if (raw.size < HEADER_LEN) return null
            if (raw[0] != MAGIC[0] || raw[1] != MAGIC[1] || raw[2] != MAGIC[2] || raw[3] != MAGIC[3]) return null
            val bb = ByteBuffer.wrap(raw)
            bb.position(4)
            val streamId = bb.int
            val seq = bb.int
            val type = bb.get()
            val len = bb.short.toInt() and 0xFFFF
            if (raw.size != HEADER_LEN + len) return null
            val payload = ByteArray(len)
            bb.get(payload)
            return Frame(streamId, seq, type, payload)
        }

        fun parseNumericHostPort(spec: String): Pair<String, Int>? {
            val trimmed = spec.trim()
            if (trimmed.isEmpty() || trimmed.length > 64 || trimmed.any { it.isWhitespace() || it.code < 0x20 }) return null
            val idx = trimmed.lastIndexOf(':')
            if (idx <= 0 || idx == trimmed.lastIndex) return null
            val host = trimmed.substring(0, idx).removePrefix("[").removeSuffix("]")
            val port = trimmed.substring(idx + 1).toIntOrNull() ?: return null
            if (port !in 1..65535) return null
            if (!IPV4_RE.matches(host) && !IPV6_RE.matches(host)) return null
            return host to port
        }

        fun parseHostPort(spec: String): InetSocketAddress? {
            val trimmed = spec.trim()
            if (trimmed.isEmpty() || trimmed.length > 255 || trimmed.any { it.isWhitespace() || it.code < 0x20 }) return null
            val idx = trimmed.lastIndexOf(':')
            if (idx <= 0 || idx == trimmed.lastIndex) return null
            val host = trimmed.substring(0, idx).removePrefix("[").removeSuffix("]")
            if (host.isEmpty() || host.contains('/') || host.contains('@')) return null
            val port = trimmed.substring(idx + 1).toIntOrNull() ?: return null
            if (port !in 1..65535) return null
            return try {
                InetSocketAddress(InetAddress.getByName(host), port)
            } catch (_: Exception) {
                null
            }
        }

        private val IPV4_RE = Regex("^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$")
        private val IPV6_RE = Regex("^[0-9a-fA-F:]{2,45}$")
    }
}
