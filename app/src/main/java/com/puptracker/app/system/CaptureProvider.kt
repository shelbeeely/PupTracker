package com.puptracker.app.system

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * Lets the phone's camera app write one photo straight into this app's private cache,
 * so a proof picture never lands in the public gallery.
 */
class CaptureProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    private fun fileFor(uri: Uri): File {
        val ctx = context ?: throw FileNotFoundException("no context")
        if (shotUri(ctx) != uri) throw FileNotFoundException("no such file")
        return shotFile(ctx)
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val ctx = context ?: throw FileNotFoundException("no context")
        if (mode !in ALLOWED_MODES) throw SecurityException("Unsupported file mode")
        val target = fileFor(uri)
        val expectedDir = File(ctx.cacheDir, "capture").canonicalFile
        if (target.canonicalFile.parentFile != expectedDir) {
            throw FileNotFoundException("Invalid capture path")
        }
        return ParcelFileDescriptor.open(target, ParcelFileDescriptor.parseMode(mode))
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val f = try {
            fileFor(uri)
        } catch (_: FileNotFoundException) {
            return null
        }
        return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
            addRow(arrayOf<Any>("shot.jpg", f.length()))
        }
    }

    override fun getType(uri: Uri): String? {
        val ctx = context ?: return null
        return if (shotUri(ctx) == uri) "image/jpeg" else null
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        private val ALLOWED_MODES = setOf("r", "w", "wt", "rw", "rwt")

        fun shotUri(context: Context): Uri =
            Uri.parse("content://${context.packageName}.capture/shot.jpg")

        fun shotFile(context: Context): File {
            val dir = File(context.cacheDir, "capture")
            dir.mkdirs()
            return File(dir, "shot.jpg")
        }
    }
}
