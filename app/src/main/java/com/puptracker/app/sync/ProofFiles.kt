package com.puptracker.app.sync

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.SecureRandom
import java.util.regex.Pattern

/**
 * Proof photos and voice recordings for tasks, kept in app-private storage only.
 * Each file is named by its id: "ph-..." is a JPEG photo, "au-..." an AAC (.m4a) recording.
 */
class ProofFiles(private val dir: File) {

    fun file(id: String): File {
        if (!validId(id)) throw IllegalArgumentException("bad id")
        val resolved = File(dir, id)
        if (resolved.canonicalFile.parentFile != dir.canonicalFile) {
            throw IllegalArgumentException("path escape blocked")
        }
        return resolved
    }

    fun has(id: String?): Boolean = validId(id) && file(id!!).isFile

    /** The file's bytes, or null when it isn't here. */
    fun read(id: String): ByteArray? {
        if (!has(id)) return null
        val f = file(id)
        val len = f.length()
        if (len > MAX_AUDIO_BYTES) return null
        val b = ByteArray(len.toInt())
        return try {
            FileInputStream(f).use { input ->
                var o = 0
                while (o < b.size) {
                    val n = input.read(b, o, b.size - o)
                    if (n <= 0) break
                    o += n
                }
                if (o == b.size) b else null
            }
        } catch (_: IOException) {
            null
        }
    }

    /** Store bytes under an id, atomically. Refuses anything that doesn't look like the id's kind. */
    @Throws(IOException::class)
    fun write(id: String, b: ByteArray) {
        if (!looksRight(id, b)) throw IOException("not a proof file")
        synchronized(LOCK) {
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("no storage")
            val dest = file(id)
            val tmp = File(dir, "$id.part")
            if (tmp.canonicalFile.parentFile != dir.canonicalFile) throw IOException("bad path")
            FileOutputStream(tmp).use { out -> out.write(b) }
            if (!tmp.renameTo(dest)) {
                tmp.delete()
                throw IOException("couldn't save")
            }
        }
    }

    /** A fresh path for a recording in progress; call [adopt] when it is finished. */
    fun scratch(id: String): File {
        if (!validId(id)) throw IllegalArgumentException("bad id")
        dir.mkdirs()
        val tmp = File(dir, "$id.part")
        if (tmp.canonicalFile.parentFile != dir.canonicalFile) {
            throw IllegalArgumentException("path escape blocked")
        }
        return tmp
    }

    /** Make a finished scratch file real, if it is a sound file of a sane size. */
    fun adopt(id: String): Boolean {
        if (!validId(id)) return false
        val tmp = File(dir, "$id.part")
        if (tmp.canonicalFile.parentFile != dir.canonicalFile) return false
        val head = ByteArray(12)
        try {
            FileInputStream(tmp).use { input ->
                if (input.read(head) < 12) {
                    tmp.delete()
                    return false
                }
            }
        } catch (_: IOException) {
            tmp.delete()
            return false
        }
        val isM4a = head[4] == 'f'.code.toByte() &&
            head[5] == 't'.code.toByte() &&
            head[6] == 'y'.code.toByte() &&
            head[7] == 'p'.code.toByte()
        if (tmp.length() > MAX_AUDIO_BYTES || !isM4a) {
            tmp.delete()
            return false
        }
        synchronized(LOCK) {
            return tmp.renameTo(file(id))
        }
    }

    fun delete(id: String) {
        if (validId(id)) {
            file(id).delete()
            File(dir, "$id.part").delete()
        }
    }

    /** Ids of files stored here. */
    fun list(): List<String> {
        val out = ArrayList<String>()
        val names = dir.list() ?: return out
        for (n in names) {
            if (validId(n)) out.add(n)
        }
        return out
    }

    /** Delete every file not in [keep] and older than [minAgeMs]. Returns how many. */
    fun prune(keep: Set<String>, minAgeMs: Long, now: Long): Int {
        var n = 0
        val names = dir.list() ?: return 0
        val canonDir = dir.canonicalFile
        for (name in names) {
            val id = if (name.endsWith(".part")) name.substring(0, name.length - 5) else name
            if (!validId(id) || keep.contains(id)) continue
            val f = File(dir, name)
            if (f.canonicalFile.parentFile == canonDir && now - f.lastModified() >= minAgeMs && f.delete()) n++
        }
        return n
    }

    companion object {
        val ID: Pattern = Pattern.compile("^(ph|au)-[A-Za-z0-9_-]{8,40}$")
        const val MAX_PHOTO_BYTES = 3 * 1024 * 1024
        const val MAX_AUDIO_BYTES = 6 * 1024 * 1024
        private val LOCK = Any()

        @JvmStatic
        fun validId(id: String?): Boolean = id != null && ID.matcher(id).matches()

        @JvmStatic
        fun isPhoto(id: String): Boolean = id.startsWith("ph-")

        @JvmStatic
        fun newId(prefix: String, random: SecureRandom): String {
            val b = ByteArray(12)
            random.nextBytes(b)
            val s = StringBuilder(prefix).append('-')
            val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
            for (x in b) {
                s.append(alphabet[x.toInt() and 63])
            }
            return s.toString()
        }

        @JvmStatic
        fun mime(id: String): String = if (isPhoto(id)) "image/jpeg" else "audio/mp4"

        /** True when the bytes look like what the id says (JPEG or MP4/M4A) and fit the limit. */
        @JvmStatic
        fun looksRight(id: String, b: ByteArray?): Boolean {
            if (!validId(id) || b == null || b.size < 12) return false
            if (isPhoto(id)) {
                return b.size <= MAX_PHOTO_BYTES &&
                    (b[0].toInt() and 0xFF) == 0xFF &&
                    (b[1].toInt() and 0xFF) == 0xD8
            }
            return b.size <= MAX_AUDIO_BYTES &&
                b[4] == 'f'.code.toByte() &&
                b[5] == 't'.code.toByte() &&
                b[6] == 'y'.code.toByte() &&
                b[7] == 'p'.code.toByte()
        }
    }
}
