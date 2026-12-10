package com.puptracker.app.crdt

import java.io.ByteArrayOutputStream

/**
 * Pure-Kotlin RFC 4648 Base64 encoder/decoder compatible with Android API 24+ and plain JVM tests
 * without requiring API 26's [java.util.Base64] or core library desugaring.
 */
object Base64Compat {
    private const val STD = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private const val URL = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    private val DECODE_TABLE = IntArray(128) { -1 }.apply {
        for (i in STD.indices) {
            this[STD[i].code] = i
        }
        this['-'.code] = 62
        this['_'.code] = 63
    }

    fun encodeNoPad(bytes: ByteArray): String = encode(bytes, STD)

    fun encodeStdPadded(bytes: ByteArray): String {
        val raw = encode(bytes, STD)
        val rem = bytes.size % 3
        return when (rem) {
            1 -> "$raw=="
            2 -> "$raw="
            else -> raw
        }
    }

    fun encodeUrlNoPad(bytes: ByteArray): String = encode(bytes, URL)

    fun decode(input: String): ByteArray {
        val out = ByteArrayOutputStream((input.length * 3) / 4 + 3)
        var acc = 0
        var bits = 0
        for (ch in input) {
            if (ch == '=' || ch.isWhitespace()) continue
            val c = ch.code
            val v = if (c < 128) DECODE_TABLE[c] else -1
            if (v < 0) throw IllegalArgumentException("Invalid Base64 character: $ch")
            acc = (acc shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((acc ushr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }

    private fun encode(bytes: ByteArray, alphabet: String): String {
        if (bytes.isEmpty()) return ""
        val sb = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val hasB1 = i + 1 < bytes.size
            val hasB2 = i + 2 < bytes.size
            val b1 = if (hasB1) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (hasB2) bytes[i + 2].toInt() and 0xFF else 0
            val triple = (b0 shl 16) or (b1 shl 8) or b2
            sb.append(alphabet[(triple ushr 18) and 0x3F])
            sb.append(alphabet[(triple ushr 12) and 0x3F])
            if (hasB1) sb.append(alphabet[(triple ushr 6) and 0x3F])
            if (hasB2) sb.append(alphabet[triple and 0x3F])
            i += 3
        }
        return sb.toString()
    }
}
