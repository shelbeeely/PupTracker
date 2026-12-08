package com.puptracker.app.system

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Rect
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.util.Base64
import com.puptracker.app.core.PupLimits
import com.puptracker.app.sync.ProofFiles
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Turns picked pictures into small square avatar data URLs (160x160 JPEG)
 * or larger uncropped proof JPEGs within ProofFiles.MAX_PHOTO_BYTES.
 */
object PhotoCrop {
    const val SIZE = 160
    const val MAX_DATA_URL = PupLimits.PHOTO
    const val PROOF_SIDE = 1600
    private const val MAX_DECODED_PIXELS = 16_000_000L

    @Throws(IOException::class)
    fun toDataUrl(cr: ContentResolver, uri: Uri): String {
        val orientation = intArrayOf(1)
        val dims = dims(cr, uri)
        val src = decode(cr, uri, sampleSize(dims[0], dims[1]), orientation)
        return encode(crop(src, orientation[0]))
    }

    @Throws(IOException::class)
    fun toProofJpeg(cr: ContentResolver, uri: Uri): ByteArray {
        val d = dims(cr, uri)
        var sample = 1
        while (max(d[0], d[1]) / (sample * 2) >= PROOF_SIDE) sample *= 2
        while (d[0].toLong() * d[1] / (sample.toLong() * sample) > MAX_DECODED_PIXELS) sample *= 2
        val orientation = intArrayOf(1)
        val src = decode(cr, uri, sample, orientation)
        var up = upright(src, orientation[0])
        val scale = min(1f, PROOF_SIDE / max(up.width, up.height).toFloat())
        if (scale < 1f) {
            up = Bitmap.createScaledBitmap(
                up,
                (up.width * scale).roundToInt(),
                (up.height * scale).roundToInt(),
                true
            )
        }
        val out = Bitmap.createBitmap(up.width, up.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(0xFF241A2D.toInt())
        canvas.drawBitmap(up, 0f, 0f, null)
        for (q in intArrayOf(82, 70, 55)) {
            val buf = ByteArrayOutputStream()
            out.compress(Bitmap.CompressFormat.JPEG, q, buf)
            if (buf.size() <= ProofFiles.MAX_PHOTO_BYTES) return buf.toByteArray()
        }
        throw IOException("too large")
    }

    @Throws(IOException::class)
    private fun dims(cr: ContentResolver, uri: Uri): IntArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            ?: throw IOException("unreadable")
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("not an image")
        return intArrayOf(bounds.outWidth, bounds.outHeight)
    }

    @Throws(IOException::class)
    private fun decode(cr: ContentResolver, uri: Uri, sample: Int, orientationOut: IntArray): Bitmap {
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val src = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            ?: throw IOException("unreadable")
        orientationOut[0] = 1
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                cr.openInputStream(uri)?.use { input ->
                    orientationOut[0] = ExifInterface(input).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                }
            } catch (_: Exception) {
            }
        }
        return src
    }

    fun sampleSize(w: Int, h: Int): Int {
        var sample = 1
        while (min(w, h) / (sample * 2) >= SIZE) sample *= 2
        while (w.toLong() * h / (sample.toLong() * sample) > MAX_DECODED_PIXELS) sample *= 2
        return sample
    }

    fun crop(src: Bitmap, orientation: Int): Bitmap {
        val up = upright(src, orientation)
        val w = up.width
        val h = up.height
        val side = min(w, h)
        val x = (w - side) / 2
        val y = if (h > w) ((h - side) * 0.35f).roundToInt() else (h - side) / 2
        val square = Bitmap.createBitmap(up, x, y, side, side)
        return Bitmap.createScaledBitmap(square, SIZE, SIZE, true)
    }

    fun upright(src: Bitmap, orientation: Int): Bitmap {
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                m.postRotate(90f)
                m.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                m.postRotate(270f)
                m.postScale(-1f, 1f)
            }
        }
        return if (m.isIdentity) src else Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    @Throws(IOException::class)
    fun encode(bmp: Bitmap): String {
        val out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(0xFF241A2D.toInt())
        c.drawBitmap(bmp, null, Rect(0, 0, SIZE, SIZE), null)
        for (q in intArrayOf(85, 70, 55, 40)) {
            val buf = ByteArrayOutputStream()
            out.compress(Bitmap.CompressFormat.JPEG, q, buf)
            val url = "data:image/jpeg;base64," + Base64.encodeToString(buf.toByteArray(), Base64.NO_WRAP)
            if (url.length <= MAX_DATA_URL) return url
        }
        throw IOException("too large")
    }
}
