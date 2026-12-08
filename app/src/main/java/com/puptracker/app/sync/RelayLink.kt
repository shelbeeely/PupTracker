package com.puptracker.app.sync

import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Meeting the partner through a relay computer running PupRelay.
 */
object RelayLink {
    const val DEFAULT_PORT = 48400
    val MAGIC: ByteArray = "PUPRLY1".toByteArray(StandardCharsets.US_ASCII)
    const val TOKEN_LEN = 32
    const val PHONE_LEN = 16
    const val WAIT: Byte = 'W'.code.toByte()
    const val GO: Byte = 'G'.code.toByte()
    const val NO: Byte = 'X'.code.toByte()
    const val SETTLE_MS = 400L
    private val TOKEN_LABEL = "PUPRLY-T".toByteArray(StandardCharsets.US_ASCII)

    @JvmStatic
    @Throws(GeneralSecurityException::class)
    fun token(key: ByteArray): ByteArray = RemoteLink.hmac(key, TOKEN_LABEL)

    @JvmStatic
    fun hello(token: ByteArray, phone: ByteArray): ByteArray = SyncProtocol.concat(MAGIC, token, phone)

    class Met(val socket: Socket, val match: ByteArray)

    class Outcome {
        @Volatile
        var reached: Boolean = false
        @Volatile
        var refused: Boolean = false
    }

    @JvmStatic
    fun meet(
        relay: InetSocketAddress,
        token: ByteArray,
        phone: ByteArray,
        deadlineMs: Long,
        stop: AtomicBoolean,
        outcome: Outcome?
    ): Met? {
        val s = Socket()
        try {
            val left = deadlineMs - System.currentTimeMillis()
            if (left < 500) return null
            s.connect(relay, minOf(left, 5000L).toInt())
            s.tcpNoDelay = true
            val out = s.getOutputStream()
            out.write(hello(token, phone))
            out.flush()
            val input = s.getInputStream()
            s.soTimeout = 300
            var waiting = false
            while (true) {
                if (stop.get() || System.currentTimeMillis() > deadlineMs) {
                    close(s)
                    return null
                }
                val b = try {
                    input.read()
                } catch (_: SocketTimeoutException) {
                    continue
                }
                if (b < 0) {
                    close(s)
                    return null
                }
                if (b == WAIT.toInt() && !waiting) {
                    waiting = true
                    if (outcome != null) outcome.reached = true
                    continue
                }
                if (b == GO.toInt() && waiting) {
                    val match = readFully(input, 8, deadlineMs)
                    if (match == null) {
                        close(s)
                        return null
                    }
                    s.soTimeout = 0
                    return Met(s, match)
                }
                if (b == NO.toInt() && outcome != null) {
                    outcome.reached = true
                    outcome.refused = true
                }
                close(s)
                return null
            }
        } catch (_: IOException) {
            close(s)
            return null
        }
    }

    @JvmStatic
    fun meetAny(
        relays: List<InetSocketAddress>,
        token: ByteArray,
        phone: ByteArray,
        deadlineMs: Long,
        stop: AtomicBoolean,
        outcome: Outcome?
    ): Socket? {
        if (relays.isEmpty()) return null
        val results = LinkedBlockingQueue<Any>()
        val running = AtomicInteger(relays.size)
        val done = AtomicBoolean()
        val lock = Any()
        for (r in relays) {
            Thread({
                val m = meet(r, token, phone, deadlineMs, stop, outcome)
                synchronized(lock) {
                    if (m != null && done.get()) close(m.socket)
                    else results.add(m ?: "none")
                }
                running.decrementAndGet()
            }, "pup-relay-try").apply { isDaemon = true; start() }
        }
        val got = ArrayList<Met>()
        var finished = 0
        var settleUntil = 0L
        try {
            while (finished < relays.size) {
                val now = System.currentTimeMillis()
                val until = if (got.isEmpty()) deadlineMs + 1000 else settleUntil
                if (now >= until || stop.get()) break
                val o = results.poll(minOf(until - now, 300L), TimeUnit.MILLISECONDS) ?: continue
                finished++
                if (o is Met) {
                    got.add(o)
                    if (settleUntil == 0L) settleUntil = System.currentTimeMillis() + SETTLE_MS
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        synchronized(lock) {
            done.set(true)
            while (true) {
                val o = results.poll() ?: break
                if (o is Met) got.add(o)
            }
        }
        var best: Met? = null
        for (m in got) {
            if (best == null || RemoteLink.compareUnsigned(m.match, best.match) < 0) best = m
        }
        for (m in got) {
            if (m != best) close(m.socket)
        }
        if (best == null || stop.get()) {
            best?.let { close(it.socket) }
            return null
        }
        return best.socket
    }

    @JvmStatic
    @Throws(IOException::class)
    fun check(relay: InetSocketAddress, timeoutMs: Int): Long {
        val t0 = System.currentTimeMillis()
        Socket().use { s ->
            s.connect(relay, timeoutMs)
            s.soTimeout = timeoutMs
            s.getOutputStream().write(hello(ByteArray(TOKEN_LEN), ByteArray(PHONE_LEN)))
            val b = s.getInputStream().read()
            if (b != WAIT.toInt()) throw IOException("not a Pup Tracker relay")
        }
        return System.currentTimeMillis() - t0
    }

    @Throws(IOException::class)
    private fun readFully(input: InputStream, n: Int, deadlineMs: Long): ByteArray? {
        val b = ByteArray(n)
        var got = 0
        while (got < n) {
            if (System.currentTimeMillis() > deadlineMs + 2000) return null
            val r = try {
                input.read(b, got, n - got)
            } catch (_: SocketTimeoutException) {
                continue
            }
            if (r < 0) return null
            got += r
        }
        return b
    }

    @JvmStatic
    fun close(s: Socket?) {
        try {
            s?.close()
        } catch (_: IOException) {
        }
    }
}
