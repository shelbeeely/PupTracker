package com.puptracker.app.mesh

import android.graphics.Bitmap
import android.graphics.Color
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.puptracker.app.core.CoreHelpers
import com.puptracker.app.core.PupConstants
import com.puptracker.app.crdt.PeerIdentity
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Collections
import java.util.EnumMap

/**
 * Signed QR-based authenticated key exchange (`pupqr1://pair?...`) plus offline ZXing QR encoding/decoding
 * and CameraX live YUV frame analysis (no proprietary Play Services ML Kit dependency).
 */
object QrKeyExchange {
    const val SCHEME = "pupqr1"
    const val HOST = "pair"
    const val DEFAULT_TTL_MS = 15L * 60_000L

    private val seenNonces = Collections.synchronizedSet(LinkedHashSet<String>())
    private val random = SecureRandom()

    data class VerifiedQrInvite(
        val peerId: String,
        val deviceId: String,
        val pubKeyB64: String,
        val name: String,
        val role: String,
        val addrs: List<String>,
        val nonce: String,
        val expiresAtMs: Long,
        val signatureB64: String
    )

    sealed interface ParseResult {
        data class Valid(val invite: VerifiedQrInvite) : ParseResult
        data class Invalid(val reason: String) : ParseResult
    }

    fun createSignedUri(
        identity: PeerIdentity,
        deviceId: String,
        name: String,
        role: String,
        addrs: List<String>,
        ttlMs: Long = DEFAULT_TTL_MS,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val nonce = ByteArray(8).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val exp = nowMs + ttlMs
        val cleanName = name.trim().take(32).ifEmpty { "Pup" }
        val cleanRole = role.trim().ifEmpty { "solo" }
        val addrsJoined = addrs.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(6).joinToString(",")
        val canonical = canonicalString(
            peerId = identity.peerId,
            deviceId = deviceId,
            pubKeyB64 = identity.publicKeyB64,
            name = cleanName,
            role = cleanRole,
            addrsJoined = addrsJoined,
            nonce = nonce,
            exp = exp
        )
        val sig = identity.sign(canonical.toByteArray(StandardCharsets.UTF_8))
        return buildString {
            append("$SCHEME://$HOST?v=1")
            append("&peer=").append(enc(identity.peerId))
            append("&dev=").append(enc(deviceId))
            append("&pub=").append(enc(identity.publicKeyB64))
            append("&name=").append(enc(cleanName))
            append("&role=").append(enc(cleanRole))
            append("&addrs=").append(enc(addrsJoined))
            append("&nonce=").append(enc(nonce))
            append("&exp=").append(exp)
            append("&sig=").append(enc(sig))
        }
    }

    /**
     * Pure-Kotlin parser and ECDSA signature verifier for `pupqr1://pair?...` payloads.
     */
    fun parseAndVerifyUri(
        raw: String,
        nowMs: Long = System.currentTimeMillis(),
        enforceReplayProtection: Boolean = true
    ): ParseResult {
        val trimmed = raw.trim()
        if (trimmed.length > MAX_URI_LENGTH) {
            return ParseResult.Invalid("QR pairing link is too large")
        }
        val prefix = "$SCHEME://$HOST?"
        if (!trimmed.startsWith(prefix)) {
            return ParseResult.Invalid("Not a Pup Tracker QR pairing link")
        }
        val query = trimmed.substring(prefix.length)
        val params = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            if (params.size > 16) return ParseResult.Invalid("Malformed QR parameters")
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val k = dec(pair.substring(0, eq))
                val v = dec(pair.substring(eq + 1))
                params[k] = v
            }
        }
        val peerId = params["peer"] ?: return ParseResult.Invalid("Missing peerId")
        val deviceId = params["dev"] ?: return ParseResult.Invalid("Missing deviceId")
        if (!PupConstants.ID_RE.matches(deviceId)) {
            return ParseResult.Invalid("Invalid deviceId in QR invite")
        }
        val pubB64 = params["pub"] ?: return ParseResult.Invalid("Missing public key")
        val rawName = params["name"] ?: "Partner"
        val rawRole = params["role"] ?: "solo"
        val role = if (rawRole in PupConstants.ROLES) rawRole else return ParseResult.Invalid("Invalid role in QR invite")
        val addrsJoined = params["addrs"] ?: ""
        val nonce = params["nonce"] ?: return ParseResult.Invalid("Missing nonce")
        val exp = params["exp"]?.toLongOrNull() ?: return ParseResult.Invalid("Missing expiry")
        val sig = params["sig"] ?: return ParseResult.Invalid("Missing signature")

        if (nowMs > exp) return ParseResult.Invalid("QR invite has expired")
        val derivedPeer = PeerIdentity.derivePeerIdFromB64(pubB64)
            ?: return ParseResult.Invalid("Invalid peer public key")
        if (derivedPeer != peerId) return ParseResult.Invalid("PeerId does not match public key")

        val canonical = canonicalString(peerId, deviceId, pubB64, rawName, rawRole, addrsJoined, nonce, exp)
        if (!PeerIdentity.verify(pubB64, canonical.toByteArray(StandardCharsets.UTF_8), sig)) {
            return ParseResult.Invalid("Invalid cryptographic QR signature")
        }
        if (enforceReplayProtection) {
            synchronized(seenNonces) {
                if (seenNonces.size > 512) {
                    val first = seenNonces.firstOrNull()
                    if (first != null) seenNonces.remove(first)
                }
                if (!seenNonces.add("$peerId:$nonce")) {
                    return ParseResult.Invalid("This QR code was already scanned")
                }
            }
        }
        val safeName = CoreHelpers.cleanText(rawName, 32).ifEmpty { "Partner" }
        val addrs = addrsJoined.split(',')
            .map { it.trim() }
            .filter { it.startsWith("/") && it.length <= 200 && !it.any { c -> c.code < 0x20 } }
            .distinct()
            .take(6)
        return ParseResult.Valid(
            VerifiedQrInvite(
                peerId = peerId,
                deviceId = deviceId,
                pubKeyB64 = pubB64,
                name = safeName,
                role = role,
                addrs = addrs,
                nonce = nonce,
                expiresAtMs = exp,
                signatureB64 = sig
            )
        )
    }

    private const val MAX_URI_LENGTH = 4096

    fun generateQrBitmap(content: String, sizePx: Int = 640): Bitmap? {
        if (content.isBlank()) return null
        return try {
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx)
            val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            val pixels = IntArray(sizePx * sizePx)
            for (y in 0 until sizePx) {
                val offset = y * sizePx
                for (x in 0 until sizePx) {
                    pixels[offset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            bmp.setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
            bmp
        } catch (_: Exception) {
            null
        }
    }

    fun decodeQrFromBitmap(bitmap: Bitmap): String? {
        return try {
            val w = bitmap.width
            val h = bitmap.height
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val source = RGBLuminanceSource(w, h, pixels)
            val binary = BinaryBitmap(HybridBinarizer(source))
            val reader = MultiFormatReader().apply {
                setHints(EnumMap<DecodeHintType, Any>(DecodeHintType::class.java).apply {
                    put(DecodeHintType.POSSIBLE_FORMATS, listOf(BarcodeFormat.QR_CODE))
                    put(DecodeHintType.TRY_HARDER, true)
                })
            }
            reader.decodeWithState(binary).text
        } catch (_: Exception) {
            null
        }
    }

    class QrCameraAnalyzer(
        private val onQrDetected: (String) -> Unit
    ) : ImageAnalysis.Analyzer {
        private val reader = MultiFormatReader().apply {
            setHints(EnumMap<DecodeHintType, Any>(DecodeHintType::class.java).apply {
                put(DecodeHintType.POSSIBLE_FORMATS, listOf(BarcodeFormat.QR_CODE))
            })
        }
        @Volatile
        private var lastHitAt = 0L

        override fun analyze(image: ImageProxy) {
            try {
                val now = System.currentTimeMillis()
                if (now - lastHitAt < 900L) return
                val yPlane = image.planes.firstOrNull() ?: return
                val buffer = yPlane.buffer
                val bytes = ByteArray(buffer.remaining())
                buffer.get(bytes)
                val rowStride = yPlane.rowStride
                val w = image.width
                val h = image.height
                val yuv = if (rowStride == w) {
                    bytes
                } else {
                    ByteArray(w * h).also { out ->
                        for (row in 0 until h) {
                            val srcOff = row * rowStride
                            val len = minOf(w, bytes.size - srcOff)
                            if (len > 0) System.arraycopy(bytes, srcOff, out, row * w, len)
                        }
                    }
                }
                val src = PlanarYUVLuminanceSource(yuv, w, h, 0, 0, w, h, false)
                val res = reader.decodeWithState(BinaryBitmap(HybridBinarizer(src)))
                if (!res.text.isNullOrBlank()) {
                    lastHitAt = now
                    onQrDetected(res.text)
                }
            } catch (_: Exception) {
            } finally {
                reader.reset()
                image.close()
            }
        }
    }

    private fun canonicalString(
        peerId: String,
        deviceId: String,
        pubKeyB64: String,
        name: String,
        role: String,
        addrsJoined: String,
        nonce: String,
        exp: Long
    ): String = listOf(peerId, deviceId, pubKeyB64, name, role, addrsJoined, nonce, exp.toString()).joinToString("\n")

    private fun enc(v: String): String = URLEncoder.encode(v, StandardCharsets.UTF_8.name())
    private fun dec(v: String): String = try {
        URLDecoder.decode(v, StandardCharsets.UTF_8.name())
    } catch (_: Exception) {
        v
    }
}
