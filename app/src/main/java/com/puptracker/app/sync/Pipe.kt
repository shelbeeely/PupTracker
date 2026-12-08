package com.puptracker.app.sync

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket

/** One open connection to the partner: a TCP socket, or a UDP stream ([UdpLink.Conn]). */
interface Pipe : Closeable {
    @Throws(IOException::class)
    fun input(): InputStream

    @Throws(IOException::class)
    fun out(): OutputStream

    @Throws(IOException::class)
    fun setReadTimeout(ms: Int)

    fun remoteHost(): String

    override fun close()

    companion object {
        @JvmStatic
        fun of(s: Socket): Pipe = object : Pipe {
            override fun input(): InputStream = s.getInputStream()
            override fun out(): OutputStream = s.getOutputStream()
            override fun setReadTimeout(ms: Int) {
                s.soTimeout = ms
            }
            override fun remoteHost(): String = s.inetAddress?.hostAddress ?: ""
            override fun close() {
                try {
                    s.close()
                } catch (_: IOException) {
                }
            }
        }

        @JvmStatic
        fun of(c: UdpLink.Conn): Pipe = object : Pipe {
            override fun input(): InputStream = c.input()
            override fun out(): OutputStream = c.out()
            override fun setReadTimeout(ms: Int) {
                c.setReadTimeout(ms)
            }
            override fun remoteHost(): String = c.remoteHost()
            override fun close() {
                c.close()
            }
        }
    }
}
