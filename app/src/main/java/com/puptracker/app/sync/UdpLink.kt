package com.puptracker.app.sync

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.Random
import java.util.TreeMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.withLock
import kotlin.math.abs

/**
 * UDP firewall punch and reliable ordered encrypted byte stream on top of it.
 */
object UdpLink {
    const val PORT = 47393
    const val PORT_BASE = 45000
    const val PORT_SPAN = 2000
    private val PORT_LABEL = "PUPU3".toByteArray(StandardCharsets.US_ASCII)
    const val MSS = 1100
    const val HELLO: Byte = 'H'.code.toByte()
    const val DATA: Byte = 'D'.code.toByte()
    const val ACK: Byte = 'A'.code.toByte()
    const val NONCE = 16
    const val HELLO_TAG = 16
    const val TAG = 8
    const val ID = 8
    const val HELLO_LEN = 1 + NONCE + NONCE + HELLO_TAG
    const val DATA_HEAD = 1 + ID + 4 + 1
    const val ACK_LEN = 1 + ID + 4 + 8 + TAG
    const val FLAG_FIN: Byte = 1
    private val HELLO_LABEL = "PUPU1".toByteArray(StandardCharsets.US_ASCII)
    private val SESSION_LABEL = "PUPU2".toByteArray(StandardCharsets.US_ASCII)
    private val ZERO = ByteArray(NONCE)
    private const val HELLO_EVERY_MS = 200L

    @Volatile
    var testLoss: Double = 0.0
    private val LOSS = Random(7)

    @JvmStatic
    @Throws(GeneralSecurityException::class)
    fun hello(key: ByteArray, mine: ByteArray, echo: ByteArray?): ByteArray {
        val e = echo ?: ZERO
        val tag = RemoteLink.hmac(key, HELLO_LABEL, byteArrayOf(HELLO), mine, e).copyOf(HELLO_TAG)
        return SyncProtocol.concat(byteArrayOf(HELLO), mine, e, tag)
    }

    @JvmStatic
    fun readHello(key: ByteArray, buf: ByteArray, off: Int, len: Int): Array<ByteArray>? {
        if (len != HELLO_LEN || buf[off] != HELLO) return null
        val nonce = buf.copyOfRange(off + 1, off + 1 + NONCE)
        val echo = buf.copyOfRange(off + 1 + NONCE, off + 1 + 2 * NONCE)
        val tag = buf.copyOfRange(off + 1 + 2 * NONCE, off + HELLO_LEN)
        return try {
            val want = RemoteLink.hmac(key, HELLO_LABEL, byteArrayOf(HELLO), nonce, echo).copyOf(HELLO_TAG)
            if (MessageDigest.isEqual(want, tag)) arrayOf(nonce, echo) else null
        } catch (_: GeneralSecurityException) {
            null
        }
    }

    @JvmStatic
    fun portFor(key: ByteArray): Int = try {
        val h = RemoteLink.hmac(key, PORT_LABEL)
        PORT_BASE + ((((h[0].toInt() and 0xff) shl 8) or (h[1].toInt() and 0xff)) % PORT_SPAN)
    } catch (_: GeneralSecurityException) {
        PORT
    }

    @JvmStatic
    @Throws(IOException::class)
    fun open(local: InetAddress, port: Int): DatagramSocket = try {
        DatagramSocket(InetSocketAddress(local, port))
    } catch (_: IOException) {
        DatagramSocket(InetSocketAddress(local, 0))
    }

    @JvmStatic
    fun punch(
        socks: List<DatagramSocket>,
        targets: List<InetSocketAddress>,
        key: ByteArray,
        deadline: Long,
        stop: AtomicBoolean,
        random: SecureRandom
    ): Conn? {
        val mine = ByteArray(NONCE).also { random.nextBytes(it) }
        val theirsLock = Any()
        var theirs: ByteArray? = null
        val met = LinkedBlockingQueue<Array<Any>>()
        val done = AtomicBoolean()
        val listeners = ArrayList<Thread>()
        for (s in socks) {
            val t = Thread({
                listen(s, key, mine, theirsLock, { theirs }, { theirs = it }, met, done, stop)
            }, "pup-udp-meet").apply {
                isDaemon = true
                start()
            }
            listeners.add(t)
        }
        var win: Array<Any>? = null
        try {
            while (win == null && !stop.get()) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) break
                val echo = synchronized(theirsLock) { theirs }
                val h = hello(key, mine, echo)
                for (s in socks) {
                    for (t in targets) {
                        if (s.localAddress.javaClass != t.address.javaClass && !s.localAddress.isAnyLocalAddress) continue
                        try {
                            s.send(DatagramPacket(h, h.size, t))
                        } catch (_: IOException) {
                        }
                    }
                }
                win = met.poll(minOf(left, HELLO_EVERY_MS), TimeUnit.MILLISECONDS)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (_: GeneralSecurityException) {
            win = null
        }
        done.set(true)
        for (t in listeners) {
            try {
                t.join(1000)
            } catch (_: InterruptedException) {
                break
            }
        }
        if (win != null) {
            try {
                return Conn(socks, win[0] as DatagramSocket, win[1] as InetSocketAddress, key, mine, win[2] as ByteArray)
            } catch (_: GeneralSecurityException) {
            }
        }
        for (s in socks) s.close()
        return null
    }

    private fun listen(
        s: DatagramSocket,
        key: ByteArray,
        mine: ByteArray,
        theirsLock: Any,
        getTheirs: () -> ByteArray?,
        setTheirs: (ByteArray) -> Unit,
        met: LinkedBlockingQueue<Array<Any>>,
        done: AtomicBoolean,
        stop: AtomicBoolean
    ) {
        val buf = ByteArray(2048)
        try {
            s.soTimeout = 100
        } catch (_: IOException) {
            return
        }
        while (!done.get() && !stop.get()) {
            val p = DatagramPacket(buf, buf.size)
            try {
                s.receive(p)
            } catch (_: SocketTimeoutException) {
                continue
            } catch (_: IOException) {
                return
            }
            val h = readHello(key, p.data, p.offset, p.length)
            if (h == null || h[0].contentEquals(mine)) continue
            synchronized(theirsLock) { setTheirs(h[0]) }
            try {
                val reply = hello(key, mine, h[0])
                s.send(DatagramPacket(reply, reply.size, p.socketAddress))
            } catch (_: Exception) {
            }
            if (h[1].contentEquals(mine)) {
                met.offer(arrayOf(s, p.socketAddress, h[0]))
                return
            }
        }
    }

    class Conn internal constructor(
        socks: List<DatagramSocket>,
        @Volatile private var sock: DatagramSocket,
        @Volatile private var peer: InetSocketAddress,
        key: ByteArray,
        private val mine: ByteArray,
        private val theirs: ByteArray
    ) : Closeable {
        private val socks = ArrayList(socks)
        private val key = key.clone()
        private val id: ByteArray
        private val mac: Mac
        private val follows: Boolean
        private val lock = ReentrantLock()
        private val cond = lock.newCondition()

        private val inflight = TreeMap<Int, Seg>()
        private val pending = ByteArrayOutputStream()
        private var pendingSince = 0L
        private var sndNext = 0
        private var finSent = false
        private var cwnd = 16.0
        private var srtt = -1L
        private var rttvar = 0L
        private var rto = 600L
        private var lastAckSeen = -1
        private var dupAcks = 0

        private val early = TreeMap<Int, ByteArray>()
        private val readable = ArrayDeque<ByteArray>()
        private var head: ByteArray? = null
        private var headPos = 0
        private var rcvNext = 0
        private var eof = false

        private var failure: IOException? = null
        @Volatile
        private var closed = false
        private var lastHeard = System.currentTimeMillis()
        private var lastSent = System.currentTimeMillis()
        private var readTimeoutMs = 30_000

        private class Seg(val seq: Int, val packet: ByteArray) {
            var sentAt = 0L
            var tries = 0
        }

        private val inputStream = object : InputStream() {
            override fun read(): Int {
                val b = ByteArray(1)
                val n = read(b, 0, 1)
                return if (n < 0) -1 else b[0].toInt() and 0xff
            }
            override fun read(b: ByteArray, off: Int, len: Int): Int = this@Conn.read(b, off, len)
            override fun close() = this@Conn.close()
        }

        private val outputStream = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) = this@Conn.write(b, off, len)
            override fun flush() = this@Conn.flush()
            override fun close() = this@Conn.close()
        }

        init {
            val mineFirst = RemoteLink.compareUnsigned(mine, theirs) < 0
            follows = !mineFirst
            val sk = RemoteLink.hmac(key, SESSION_LABEL, if (mineFirst) mine else theirs, if (mineFirst) theirs else mine)
            id = sk.copyOf(ID)
            mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(sk, "HmacSHA256"))
            for (s in this.socks) {
                Thread({ receive(s) }, "pup-udp-in").apply { isDaemon = true; start() }
            }
            Thread({ ticking() }, "pup-udp").apply { isDaemon = true; start() }
        }

        fun remoteHost(): String = peer.address.hostAddress ?: ""
        fun remote(): InetSocketAddress = peer
        fun setReadTimeout(ms: Int) = lock.withLock { readTimeoutMs = ms }
        fun input(): InputStream = inputStream
        fun out(): OutputStream = outputStream

        @Throws(IOException::class)
        private fun read(b: ByteArray, off: Int, len: Int): Int = lock.withLock {
            if (len == 0) return 0
            val until = System.currentTimeMillis() + readTimeoutMs
            while (head == null) {
                head = readable.poll()
                headPos = 0
                if (head != null) break
                if (eof) return -1
                checkState()
                val left = until - System.currentTimeMillis()
                if (left <= 0) throw SocketTimeoutException("read timed out")
                try {
                    cond.await(minOf(left, 500L), TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    throw InterruptedIOException()
                }
            }
            val cur = head!!
            val n = minOf(len, cur.size - headPos)
            System.arraycopy(cur, headPos, b, off, n)
            headPos += n
            if (headPos >= cur.size) head = null
            n
        }

        @Throws(IOException::class)
        private fun checkState() {
            failure?.let { throw it }
            if (closed) throw IOException("closed")
        }

        @Throws(IOException::class)
        private fun write(b: ByteArray, off: Int, len: Int) = lock.withLock {
            checkState()
            if (finSent) throw IOException("closed for writing")
            if (pending.size() == 0) pendingSince = System.currentTimeMillis()
            pending.write(b, off, len)
            while (pending.size() >= MSS) sendPending(MSS)
        }

        @Throws(IOException::class)
        private fun flush() = lock.withLock {
            checkState()
            while (pending.size() > 0) sendPending(MSS)
        }

        @Throws(IOException::class)
        private fun sendPending(max: Int) {
            waitForRoom()
            val all = pending.toByteArray()
            val n = minOf(max, all.size)
            pending.reset()
            pending.write(all, n, all.size - n)
            pendingSince = System.currentTimeMillis()
            queue(all.copyOf(n), false)
        }

        @Throws(IOException::class)
        private fun waitForRoom() {
            val until = System.currentTimeMillis() + DEAD_MS
            while (inflight.size >= cwnd.toInt()) {
                checkState()
                val left = until - System.currentTimeMillis()
                if (left <= 0) throw SocketTimeoutException("partner stopped acknowledging")
                try {
                    cond.await(minOf(left, 500L), TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    throw InterruptedIOException()
                }
            }
        }

        private fun queue(data: ByteArray, fin: Boolean) {
            val seq = sndNext++
            val p = ByteArray(DATA_HEAD + data.size + TAG)
            p[0] = DATA
            System.arraycopy(id, 0, p, 1, ID)
            putInt(p, 1 + ID, seq)
            p[1 + ID + 4] = if (fin) FLAG_FIN else 0
            System.arraycopy(data, 0, p, DATA_HEAD, data.size)
            seal(p)
            val s = Seg(seq, p)
            inflight[seq] = s
            transmit(s)
        }

        private fun transmit(s: Seg) {
            s.sentAt = System.currentTimeMillis()
            s.tries++
            send(s.packet)
        }

        private fun send(p: ByteArray) {
            if (testLoss > 0 && LOSS.nextDouble() < testLoss) {
                lastSent = System.currentTimeMillis()
                return
            }
            try {
                sock.send(DatagramPacket(p, p.size, peer))
                lastSent = System.currentTimeMillis()
            } catch (_: IOException) {
            }
        }

        override fun close() {
            lock.withLock {
                if (closed) return
                try {
                    if (failure == null && !finSent) {
                        while (pending.size() > 0) sendPending(MSS)
                        queue(FIN, true)
                        finSent = true
                        val until = System.currentTimeMillis() + if (eof) 0L else 3000L
                        while (inflight.isNotEmpty() && failure == null && System.currentTimeMillis() < until) {
                            cond.await(100L, TimeUnit.MILLISECONDS)
                        }
                    }
                } catch (_: IOException) {
                } catch (_: InterruptedException) {
                } finally {
                    closed = true
                    cond.signalAll()
                }
            }
            for (s in socks) s.close()
            key.fill(0)
        }

        private fun receive(s: DatagramSocket) {
            val buf = ByteArray(2048)
            try {
                s.soTimeout = 100
            } catch (_: IOException) {
                return
            }
            while (!closed) {
                val p = DatagramPacket(buf, buf.size)
                try {
                    s.receive(p)
                    handle(s, p)
                } catch (_: SocketTimeoutException) {
                } catch (e: IOException) {
                    if (!closed && s === sock) fail(e)
                    return
                }
            }
        }

        private fun ticking() {
            while (!closed) {
                try {
                    Thread.sleep(20)
                } catch (_: InterruptedException) {
                    return
                }
                tick()
            }
        }

        private fun handle(s: DatagramSocket, p: DatagramPacket) {
            val b = p.data
            val off = p.offset
            val len = p.length
            if (len < 1) return
            if (b[off] == HELLO) {
                val h = readHello(key, b, off, len)
                if (h != null && h[0].contentEquals(theirs)) {
                    try {
                        val r = hello(key, mine, theirs)
                        s.send(DatagramPacket(r, r.size, p.socketAddress))
                    } catch (_: Exception) {
                    }
                }
                return
            }
            val pkt = b.copyOfRange(off, off + len)
            if (!opened(pkt)) return
            lock.withLock {
                lastHeard = System.currentTimeMillis()
                var fresh = false
                if (pkt[0] == DATA && len >= DATA_HEAD + TAG) fresh = onData(pkt)
                else if (pkt[0] == ACK && len == ACK_LEN) fresh = onAck(pkt)
                val from = p.socketAddress
                if (follows && fresh && (s !== sock || peer != from) && from is InetSocketAddress) {
                    sock = s
                    peer = from
                }
            }
        }

        private fun onData(p: ByteArray): Boolean {
            val seq = getInt(p, 1 + ID)
            val fin = (p[1 + ID + 4].toInt() and FLAG_FIN.toInt()) != 0
            val data = if (fin) FIN else p.copyOfRange(DATA_HEAD, p.size - TAG)
            var fresh = false
            if (seq >= rcvNext && seq < rcvNext + MAX_EARLY && !early.containsKey(seq)) {
                fresh = true
                if (seq == rcvNext) {
                    deliver(data)
                    rcvNext++
                    while (true) {
                        val next = early.remove(rcvNext) ?: break
                        deliver(next)
                        rcvNext++
                    }
                } else {
                    early[seq] = data
                }
            }
            sendAck()
            return fresh
        }

        private fun deliver(data: ByteArray) {
            if (data === FIN) eof = true
            else if (data.isNotEmpty()) readable.add(data)
            cond.signalAll()
        }

        private fun sendAck() {
            val p = ByteArray(ACK_LEN)
            p[0] = ACK
            System.arraycopy(id, 0, p, 1, ID)
            putInt(p, 1 + ID, rcvNext)
            var bits = 0L
            for (s in early.keys) {
                val i = s - rcvNext - 1
                if (i in 0 until 64) bits = bits or (1L shl i)
            }
            for (i in 0 until 8) p[1 + ID + 4 + i] = (bits ushr (56 - 8 * i)).toByte()
            seal(p)
            send(p)
        }

        private fun onAck(p: ByteArray): Boolean {
            val cum = getInt(p, 1 + ID)
            var bits = 0L
            for (i in 0 until 8) bits = (bits shl 8) or (p[1 + ID + 4 + i].toLong() and 0xffL)
            val now = System.currentTimeMillis()
            var newly = 0
            val it = inflight.entries.iterator()
            while (it.hasNext()) {
                val s = it.next().value
                val i = s.seq - cum - 1
                val acked = s.seq < cum || (i in 0 until 64 && (bits and (1L shl i)) != 0L)
                if (!acked) continue
                if (s.tries == 1) sampleRtt(now - s.sentAt)
                it.remove()
                newly++
            }
            if (newly > 0) {
                cwnd = minOf(MAX_CWND.toDouble(), cwnd + newly.toDouble() / maxOf(1.0, cwnd))
                dupAcks = 0
            } else if (cum == lastAckSeen && bits != 0L && ++dupAcks == 3) {
                inflight[cum]?.let { s ->
                    transmit(s)
                    cwnd = maxOf(4.0, cwnd / 2.0)
                }
            }
            lastAckSeen = cum
            cond.signalAll()
            return newly > 0
        }

        private fun sampleRtt(r: Long) {
            if (srtt < 0) {
                srtt = r
                rttvar = r / 2
            } else {
                rttvar = (3 * rttvar + abs(srtt - r)) / 4
                srtt = (7 * srtt + r) / 8
            }
            rto = (srtt + 4 * rttvar).coerceIn(200L, 4000L)
        }

        private fun tick() = lock.withLock {
            val now = System.currentTimeMillis()
            var lost = false
            for (s in inflight.values) {
                if (now - s.sentAt < rto) continue
                if (s.tries >= MAX_TRIES) {
                    failLocked(SocketTimeoutException("partner stopped answering"))
                    return
                }
                transmit(s)
                lost = true
            }
            if (lost) {
                cwnd = maxOf(4.0, cwnd / 2.0)
                rto = minOf(4000L, rto * 2)
            }
            if (pending.size() > 0 && now - pendingSince >= FLUSH_AFTER_MS && inflight.size < cwnd.toInt()) {
                try {
                    sendPending(MSS)
                } catch (_: IOException) {
                }
            }
            if (now - lastSent >= KEEPALIVE_MS) sendAck()
            if (now - lastHeard >= DEAD_MS) failLocked(SocketTimeoutException("partner went quiet"))
        }

        private fun fail(e: IOException) = lock.withLock { failLocked(e) }

        private fun failLocked(e: IOException) {
            if (failure == null) failure = e
            cond.signalAll()
        }

        private fun seal(p: ByteArray) {
            val t = synchronized(mac) {
                mac.update(p, 0, p.size - TAG)
                mac.doFinal()
            }
            System.arraycopy(t, 0, p, p.size - TAG, TAG)
        }

        private fun opened(p: ByteArray): Boolean {
            if (p.size < 1 + ID + TAG) return false
            for (i in 0 until ID) if (p[1 + i] != id[i]) return false
            val t = synchronized(mac) {
                mac.update(p, 0, p.size - TAG)
                mac.doFinal()
            }
            return MessageDigest.isEqual(t.copyOf(TAG), p.copyOfRange(p.size - TAG, p.size))
        }

        companion object {
            const val MAX_EARLY = 512
            const val MAX_CWND = 256
            const val MAX_TRIES = 12
            const val DEAD_MS = 30_000L
            const val KEEPALIVE_MS = 5_000L
            const val FLUSH_AFTER_MS = 15L
            private val FIN = ByteArray(0)
        }
    }

    @JvmStatic
    fun putInt(b: ByteArray, at: Int, v: Int) {
        b[at] = (v ushr 24).toByte()
        b[at + 1] = (v ushr 16).toByte()
        b[at + 2] = (v ushr 8).toByte()
        b[at + 3] = v.toByte()
    }

    @JvmStatic
    fun getInt(b: ByteArray, at: Int): Int =
        ((b[at].toInt() and 0xff) shl 24) or
            ((b[at + 1].toInt() and 0xff) shl 16) or
            ((b[at + 2].toInt() and 0xff) shl 8) or
            (b[at + 3].toInt() and 0xff)
}
