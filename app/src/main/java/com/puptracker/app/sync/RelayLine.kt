package com.puptracker.app.sync

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * One always-open connection to the relay computer (2.5).
 */
class RelayLine(
    @JvmField val name: String,
    private val targets: Targets,
    pingMinutes: Int,
    private val handler: Handler
) {
    interface Handler {
        fun onState(line: RelayLine, connected: Boolean, problem: String)
        fun onPresence(line: RelayLine, inboxHex: String, present: Boolean)
        fun onLetter(line: RelayLine, inboxHex: String, id: ByteArray, slot: Int, blob: ByteArray)
    }

    fun interface Targets {
        fun get(): List<InetSocketAddress>
    }

    private val pingMinutes: Int = pingMinutes.coerceIn(1, 30)
    @Volatile
    private var pingNow: Int = this.pingMinutes
    @Volatile
    private var pingCeiling: Int = MAX_PING_MINUTES
    @Volatile
    private var pingsHeard: Int = 0
    @Volatile
    private var renewing: Boolean = false
    @JvmField
    var growAfter: Int = 3
    @JvmField
    var connectTimeoutMs: Int = 8000
    @JvmField
    var kickWaitMs: Long = 15_000

    private val writer = Executors.newSingleThreadExecutor()
    private val lock = ReentrantLock()
    private val cond = lock.newCondition()

    private var socket: Socket? = null
    private var out: OutputStream? = null
    private var claims: MutableList<ByteArray> = ArrayList()
    private var watches: MutableList<ByteArray> = ArrayList()
    private val waitingK = ArrayDeque<PostingResult>()
    private val present = HashMap<String, Boolean>()
    private var closed = false
    private var connected = false
    private var failures = 0
    private var problem = ""
    private var thread: Thread? = null

    @Volatile
    private var lastHeard: Long = 0
    @Volatile
    private var framesHeard: Long = 0

    private class PostingResult {
        val lock = ReentrantLock()
        val done = lock.newCondition()
        var value: Int = -1
        fun finish(v: Int) {
            lock.withLock {
                value = v
                done.signalAll()
            }
        }
    }

    fun start() {
        lock.withLock {
            if (thread != null || closed) return
            thread = Thread({ runLoop() }, "pup-relay-line").apply {
                isDaemon = true
                start()
            }
        }
    }

    fun close() {
        var s: Socket?
        var t: Thread?
        lock.withLock {
            closed = true
            s = socket
            t = thread
            failWaiting()
            cond.signalAll()
        }
        RelayLink.close(s)
        t?.interrupt()
        writer.shutdownNow()
    }

    fun isConnected(): Boolean = lock.withLock { connected }
    fun problem(): String = lock.withLock { problem }
    fun lastHeard(): Long = lastHeard
    fun pingMinutes(): Int = pingNow
    fun pingCeiling(): Int = pingCeiling

    fun resetPing() {
        pingNow = pingMinutes
        pingCeiling = MAX_PING_MINUTES
        pingsHeard = 0
    }

    fun diedInSilence() {
        val was = pingNow
        var below = MIN_PING_MINUTES
        for (st in PING_STEPS) if (st < was) below = st
        pingCeiling = minOf(pingCeiling, below)
        pingNow = maxOf(MIN_PING_MINUTES, was / 2)
        pingsHeard = 0
    }

    private fun heardPing(): Boolean {
        if (growAfter <= 0 || ++pingsHeard < growAfter) return false
        pingsHeard = 0
        var next = pingNow
        for (st in PING_STEPS) {
            if (st > pingNow) {
                next = st
                break
            }
        }
        next = minOf(next, minOf(pingCeiling, MAX_PING_MINUTES))
        if (next <= pingNow) return false
        pingNow = next
        return true
    }

    fun redeliver() {
        val s = lock.withLock {
            if (!connected || claims.isEmpty()) return
            SyncProtocol.concat(*claims.toTypedArray())
        }
        write('S'.code, s)
    }

    fun isPresent(inboxHex: String): Boolean = lock.withLock { connected && present[inboxHex] == true }

    fun setInterest(myClaims: List<ByteArray>, watching: List<ByteArray>) {
        val s = SyncProtocol.concat(*myClaims.toTypedArray())
        val w = SyncProtocol.concat(*watching.toTypedArray())
        lock.withLock {
            claims = ArrayList(myClaims)
            watches = ArrayList(watching)
            if (!connected) return
            present.clear()
        }
        write('S'.code, s)
        write('W'.code, w)
    }

    fun kick() = kick(false)

    fun kick(quiet: Boolean) {
        val before: Long
        lock.withLock {
            if (closed) return
            if (!connected) {
                failures = 0
                cond.signalAll()
                return
            }
            before = framesHeard
        }
        write('p'.code, ByteArray(0))
        Thread({
            val until = System.currentTimeMillis() + kickWaitMs
            while (System.currentTimeMillis() < until && framesHeard == before) {
                try {
                    Thread.sleep(250)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
            if (framesHeard == before) {
                if (quiet) diedInSilence()
                dropConnection()
            }
        }, "pup-relay-kick").apply { isDaemon = true; start() }
    }

    @Throws(IOException::class)
    fun post(inbox: ByteArray, pass: ByteArray, keep: Boolean, slot: Int, blob: ByteArray, timeoutMs: Long): Int {
        val result = PostingResult()
        val body = SyncProtocol.concat(
            inbox,
            pass,
            byteArrayOf(if (keep) 1 else 0, slot.toByte()),
            blob
        )
        lock.withLock { if (!connected) throw IOException("relay line down") }
        try {
            writer.submit {
                lock.withLock {
                    if (!connected || out == null) {
                        result.finish(-2)
                        return@submit
                    }
                    waitingK.add(result)
                }
                if (!send('M'.code, body)) result.finish(-2)
            }
        } catch (_: RejectedExecutionException) {
            throw IOException("closed")
        }
        val until = System.currentTimeMillis() + timeoutMs
        result.lock.withLock {
            while (result.value == -1) {
                val left = until - System.currentTimeMillis()
                if (left <= 0) break
                try {
                    result.done.await(left, java.util.concurrent.TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
            if (result.value < 0) throw IOException("no answer from the relay")
            return result.value
        }
    }

    fun ack(id: ByteArray) = write('A'.code, id)

    private fun write(type: Int, body: ByteArray) {
        try {
            writer.execute { send(type, body) }
        } catch (_: RejectedExecutionException) {
        }
    }

    private fun send(type: Int, body: ByteArray): Boolean {
        val o = lock.withLock { if (connected) out else null } ?: return false
        return try {
            val n = body.size
            o.write(byteArrayOf(type.toByte(), (n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()))
            o.write(body)
            o.flush()
            true
        } catch (_: IOException) {
            dropConnection()
            false
        }
    }

    private fun dropConnection() {
        val s = lock.withLock { socket }
        RelayLink.close(s)
    }

    private fun failWaiting() {
        for (r in waitingK) r.finish(-2)
        waitingK.clear()
    }

    private fun runLoop() {
        while (true) {
            lock.withLock { if (closed) return }
            var why = try {
                connectAndServe()
            } catch (_: IOException) {
                ""
            } catch (_: RuntimeException) {
                ""
            }
            var was = false
            var wait = 0L
            val renew = renewing
            renewing = false
            var shouldReturn = false
            var shouldContinue = false
            lock.withLock {
                was = connected
                connected = false
                RelayLink.close(socket)
                socket = null
                out = null
                present.clear()
                failWaiting()
                if (closed) {
                    shouldReturn = true
                } else if (renew) {
                    failures = 0
                    shouldContinue = true
                } else {
                    problem = why.ifEmpty { "unreachable" }
                    wait = BACKOFF_MS[minOf(failures, BACKOFF_MS.size - 1)]
                    failures++
                }
            }
            if (shouldReturn) return
            if (shouldContinue) continue
            if (was) handler.onState(this, false, why.ifEmpty { "unreachable" })
            lock.withLock {
                val until = System.currentTimeMillis() + wait
                while (!closed && failures > 0) {
                    val left = until - System.currentTimeMillis()
                    if (left <= 0) break
                    try {
                        cond.await(left, java.util.concurrent.TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        if (closed) return
                    }
                }
                if (closed) return
            }
        }
    }

    @Throws(IOException::class)
    private fun connectAndServe(): String {
        val list = targets.get()
        if (list.isEmpty()) return "no relay address"
        var s: Socket? = null
        for (a in list) {
            if (a.isUnresolved) continue
            val t = Socket()
            try {
                t.connect(a, connectTimeoutMs)
                s = t
                break
            } catch (_: IOException) {
                RelayLink.close(t)
            }
            lock.withLock { if (closed) return "" }
        }
        if (s == null) return "unreachable"
        s.tcpNoDelay = true
        s.keepAlive = true
        s.soTimeout = 20_000
        val o = s.getOutputStream()
        lock.withLock {
            if (closed) {
                RelayLink.close(s)
                return ""
            }
            socket = s
        }
        val ping = pingNow
        pingsHeard = 0
        o.write(SyncProtocol.concat(MAGIC, byteArrayOf(ping.toByte())))
        o.flush()
        val input = DataInputStream(BufferedInputStream(s.getInputStream(), 16 shl 10))
        val first = try {
            input.read()
        } catch (_: SocketTimeoutException) {
            return "relay needs updating"
        }
        if (first < 0) return "relay needs updating"
        if (first == RelayLink.NO.toInt()) return "relay is full"
        if (first != 'H'.code) return "not a Pup Tracker relay"
        val len = input.readInt()
        if (len < 1 || len > 64) return "not a Pup Tracker relay"
        input.readFully(ByteArray(len))
        s.soTimeout = minOf(Int.MAX_VALUE.toLong(), ping * 60_000L * 2 + 60_000).toInt()
        lastHeard = System.currentTimeMillis()
        val sClaims: ByteArray
        val wInboxes: ByteArray
        lock.withLock {
            out = BufferedOutputStream(o, 16 shl 10)
            connected = true
            failures = 0
            problem = ""
            sClaims = SyncProtocol.concat(*claims.toTypedArray())
            wInboxes = SyncProtocol.concat(*watches.toTypedArray())
        }
        write('S'.code, sClaims)
        write('W'.code, wInboxes)
        handler.onState(this, true, "")
        while (true) {
            val type = try {
                input.read()
            } catch (e: SocketTimeoutException) {
                diedInSilence()
                throw e
            }
            if (type < 0) return ""
            val len2 = input.readInt()
            if (len2 < 0 || len2 > MAX_FRAME) return "not a Pup Tracker relay"
            val body = ByteArray(len2)
            input.readFully(body)
            lastHeard = System.currentTimeMillis()
            framesHeard++
            when (type) {
                'p'.code -> {
                    write('q'.code, ByteArray(0))
                    if (heardPing()) {
                        renewing = true
                        return ""
                    }
                }
                'q'.code -> {}
                'K'.code -> {
                    val r = lock.withLock { waitingK.poll() }
                    r?.finish(if (len2 > 0) body[0].toInt() and 0xff else 0)
                }
                'P'.code -> {
                    if (len2 == 33) {
                        val inbox = hex(body, 0, 32)
                        val here = body[32].toInt() != 0
                        lock.withLock { present[inbox] = here }
                        handler.onPresence(this, inbox, here)
                    }
                }
                'D'.code -> {
                    if (len2 >= 41) {
                        handler.onLetter(
                            this,
                            hex(body, 0, 32),
                            body.copyOfRange(32, 40),
                            body[40].toInt() and 0xff,
                            body.copyOfRange(41, body.size)
                        )
                    }
                }
            }
        }
    }

    companion object {
        val MAGIC: ByteArray = "PUPLINE2".toByteArray(StandardCharsets.US_ASCII)
        const val NOW = 1
        const val KEPT = 2
        const val MAX_INTEREST = 16
        const val MAX_FRAME = (9 shl 20) + 64
        private val BACKOFF_MS = longArrayOf(2_000, 5_000, 15_000, 30_000, 60_000, 120_000, 300_000)
        const val MIN_PING_MINUTES = 2
        val PING_STEPS = intArrayOf(2, 4, 6, 8, 12, 18, 25)
        const val MAX_PING_MINUTES = 25

        @JvmStatic
        fun hex(b: ByteArray, off: Int, len: Int): String {
            val sb = StringBuilder(len * 2)
            for (i in off until off + len) {
                sb.append(String.format(Locale.ROOT, "%02x", b[i].toInt() and 0xff))
            }
            return sb.toString()
        }

        @JvmStatic
        fun unhex(h: String): ByteArray {
            val b = ByteArray(h.length / 2)
            for (i in b.indices) {
                b[i] = h.substring(2 * i, 2 * i + 2).toInt(16).toByte()
            }
            return b
        }
    }
}
