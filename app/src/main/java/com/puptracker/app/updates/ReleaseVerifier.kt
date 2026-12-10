package com.puptracker.app.updates

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.puptracker.app.crdt.PeerIdentity
import java.io.File
import java.io.FileInputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Fail-closed cryptographic verification for downloaded & manually imported release artifacts:
 * - Streaming SHA-256 checksum validation
 * - ECDSA P-256 manifest signature verification (`SHA256withECDSA`)
 * - Semantic version ordering
 * - Android APK signing certificate matching against the currently installed Pup Tracker app
 */
object ReleaseVerifier {

    fun computeSha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16_384)
        FileInputStream(file).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun computeSha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun verifySha256(actualHex: String, expectedRaw: String): Boolean {
        val cleanExpected = extractSha256Hex(expectedRaw) ?: return false
        val cleanActual = actualHex.trim().lowercase()
        if (cleanActual.length != 64) return false
        return MessageDigest.isEqual(
            cleanActual.toByteArray(StandardCharsets.UTF_8),
            cleanExpected.toByteArray(StandardCharsets.UTF_8)
        )
    }

    /**
     * Parses `sha256sum` formatted text (`<64-hex>  filename` or bare 64-hex string).
     */
    fun extractSha256Hex(raw: String): String? {
        val token = raw.trim().split(Regex("\\s+")).firstOrNull()?.lowercase() ?: return null
        return if (token.length == 64 && token.all { it in '0'..'9' || it in 'a'..'f' }) token else null
    }

    /**
     * Fail-closed ECDSA P-256 signature verification over raw release manifest bytes.
     */
    fun verifyManifestSignature(
        manifestBytes: ByteArray,
        signatureB64: String,
        trustedPublicKeyB64: String
    ): Boolean {
        if (manifestBytes.isEmpty()) return false
        if (signatureB64.isBlank() || trustedPublicKeyB64.isBlank()) return false
        return PeerIdentity.verify(trustedPublicKeyB64.trim(), manifestBytes, signatureB64.trim())
    }

    /**
     * Pure-Kotlin line/field parser for Pup Tracker's multi-platform release manifest format (`KEY=VALUE` lines
     * or compact JSON object) so unit tests run identically without Android `org.json` stubs.
     *
     * Supports line-based signed manifest (`release-manifest.txt`) OR JSON (`release-manifest.json`):
     * `version=...`, `versionCode=...`, `channel=stable|beta|dev`, `publishedAt=...`,
     * `artifact=android|<fileName>|<sha256>|<sizeBytes>|<minOs>|<rollback>`.
     */
    fun parseReleaseManifest(rawBytes: ByteArray, signatureB64: String = ""): ReleaseManifest? {
        val text = String(rawBytes, StandardCharsets.UTF_8).trim()
        if (text.isEmpty()) return null

        if (text.startsWith("{")) {
            return parseJsonManifest(text, rawBytes, signatureB64)
        }

        val props = linkedMapOf<String, String>()
        val artifacts = mutableListOf<PlatformArtifact>()
        for (rawLine in text.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val k = line.substring(0, eq).trim()
            val v = line.substring(eq + 1).trim()
            if (k == "artifact") {
                val p = v.split('|')
                if (p.size >= 4) {
                    val plat = TargetPlatform.entries.firstOrNull { it.id.equals(p[0], true) } ?: continue
                    artifacts.add(
                        PlatformArtifact(
                            platform = plat,
                            fileName = p[1],
                            sha256 = p[2].lowercase(),
                            sizeBytes = p[3].toLongOrNull() ?: 0L,
                            minOs = p.getOrNull(4) ?: "",
                            rollbackSupported = p.getOrNull(5) == "true"
                        )
                    )
                }
            } else {
                props[k] = v
            }
        }
        val ver = props["version"] ?: return null
        val code = props["versionCode"]?.toIntOrNull() ?: 0
        val chan = ReleaseChannel.fromId(props["channel"])
        val pub = props["publishedAt"] ?: ""
        val notes = props["notes"]?.replace("\\n", "\n") ?: ""
        return ReleaseManifest(ver, code, chan, pub, notes, artifacts, rawBytes, signatureB64)
    }

    private fun parseJsonManifest(
        json: String,
        rawBytes: ByteArray,
        signatureB64: String
    ): ReleaseManifest? {
        val version = extractJsonString(json, "version") ?: return null
        val versionCode = extractJsonInt(json, "versionCode") ?: 0
        val channel = ReleaseChannel.fromId(extractJsonString(json, "channel"))
        val publishedAt = extractJsonString(json, "publishedAt") ?: ""
        val notes = (extractJsonString(json, "releaseNotes") ?: "").replace("\\n", "\n")
        val artifacts = mutableListOf<PlatformArtifact>()
        val artBlock = Regex("\\{[^}]*\"platform\"\\s*:[^}]*\\}").findAll(json)
        for (m in artBlock) {
            val obj = m.value
            val pId = extractJsonString(obj, "platform") ?: continue
            val plat = TargetPlatform.entries.firstOrNull { it.id.equals(pId, true) } ?: continue
            val fileName = extractJsonString(obj, "fileName") ?: continue
            val sha = extractJsonString(obj, "sha256")?.lowercase() ?: continue
            val size = extractJsonLong(obj, "sizeBytes") ?: 0L
            val minOs = extractJsonString(obj, "minOs") ?: ""
            val rollback = obj.contains("\"rollbackSupported\":true") || obj.contains("\"rollbackSupported\": true")
            artifacts.add(PlatformArtifact(plat, fileName, sha, size, minOs, rollback))
        }
        return ReleaseManifest(version, versionCode, channel, publishedAt, notes, artifacts, rawBytes, signatureB64)
    }

    private fun extractJsonString(json: String, key: String): String? {
        val m = Regex("\"$key\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"").find(json) ?: return null
        return m.groupValues[1].replace("\\\"", "\"")
    }

    private fun extractJsonInt(json: String, key: String): Int? =
        Regex("\"$key\"\\s*:\\s*(\\d+)").find(json)?.groupValues?.get(1)?.toIntOrNull()

    private fun extractJsonLong(json: String, key: String): Long? =
        Regex("\"$key\"\\s*:\\s*(\\d+)").find(json)?.groupValues?.get(1)?.toLongOrNull()

    fun isNewerVersion(remoteTagOrVer: String, currentVer: String): Boolean {
        val rParts = normalizeVersionParts(remoteTagOrVer)
        val cParts = normalizeVersionParts(currentVer)
        val len = maxOf(rParts.size, cParts.size)
        for (i in 0 until len) {
            val r = rParts.getOrElse(i) { 0 }
            val c = cParts.getOrElse(i) { 0 }
            if (r != c) return r > c
        }
        return false
    }

    private fun normalizeVersionParts(raw: String): List<Int> {
        val core = raw.trim().removePrefix("v").substringBefore('-').substringBefore('+')
        return core.split('.').map { it.toIntOrNull() ?: 0 }
    }

    fun matchesChannel(tagName: String, prerelease: Boolean, desired: ReleaseChannel): Boolean {
        val lower = tagName.lowercase()
        return when (desired) {
            ReleaseChannel.STABLE -> !prerelease && !lower.contains("beta") && !lower.contains("dev") && !lower.contains("alpha")
            ReleaseChannel.BETA -> !lower.contains("dev") && (!prerelease || lower.contains("beta") || lower.contains("rc"))
            ReleaseChannel.DEV -> true
        }
    }

    data class PackageMetadataCheck(
        val expectedHex: String,
        val checksumPassed: Boolean,
        val signatureChecked: Boolean,
        val signaturePassed: Boolean,
        val errorSummary: String
    )

    fun verifyPackageMetadata(
        actualShaHex: String,
        expectedShaRaw: String,
        manifest: ReleaseManifest?,
        trustedPubKeyB64: String,
        installedVersionCode: Long,
        requireChecksum: Boolean
    ): PackageMetadataCheck {
        val expectedHex = extractSha256Hex(expectedShaRaw) ?: ""
        val rawChecksumOk = if (expectedHex.isNotEmpty()) {
            verifySha256(actualShaHex, expectedHex)
        } else {
            !requireChecksum
        }
        val manifestChecksumMatch = if (manifest != null) {
            val androidArt = manifest.artifacts.firstOrNull { it.platform == TargetPlatform.ANDROID }
            androidArt == null || verifySha256(actualShaHex, androidArt.sha256)
        } else true
        val effectiveChecksumOk = rawChecksumOk && manifestChecksumMatch

        val sigChecked = trustedPubKeyB64.isNotBlank()
        val sigOk = if (sigChecked) {
            manifest != null &&
                verifyManifestSignature(manifest.canonicalBytes, manifest.signatureB64, trustedPubKeyB64) &&
                (manifest.versionCode <= 0 || manifest.versionCode.toLong() >= installedVersionCode)
        } else {
            true
        }
        val err = buildString {
            if (!effectiveChecksumOk) append("SHA-256 checksum missing or mismatch. ")
            if (sigChecked && !sigOk) append("Signed release manifest missing, rolled back, or invalid. ")
        }.trim()
        return PackageMetadataCheck(
            expectedHex = expectedHex,
            checksumPassed = effectiveChecksumOk,
            signatureChecked = sigChecked,
            signaturePassed = sigOk,
            errorSummary = err
        )
    }

    fun isAllowedVersionUpgrade(candidateVersionCode: Long, installedVersionCode: Long): Boolean =
        candidateVersionCode >= installedVersionCode && candidateVersionCode > 0L

    /**
     * Checks whether the APK at [apkFile] is validly packaged for Pup Tracker, does not downgrade the
     * installed app version, and is signed by the same certificate fingerprint(s) as the installed app.
     */
    fun verifyApkMatchesInstalledApp(context: Context, apkFile: File): Pair<Boolean, String> {
        return try {
            val pm = context.packageManager
            val installedInfo = getPackageInfoCompat(pm, context.packageName)
            val installedCerts = extractCertDigests(installedInfo)
            if (installedCerts.isEmpty()) return false to "Could not read installed app signing certificate"

            @Suppress("DEPRECATION")
            val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
            val archiveInfo = if (Build.VERSION.SDK_INT >= 33) {
                pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
            } ?: return false to "Invalid or corrupted APK archive"

            if (archiveInfo.packageName != context.packageName) {
                return false to "APK package (${archiveInfo.packageName}) does not match this app"
            }

            val archiveVer = extractLongVersionCode(archiveInfo)
            val installedVer = extractLongVersionCode(installedInfo)
            if (!isAllowedVersionUpgrade(archiveVer, installedVer)) {
                return false to "Blocked APK version downgrade ($archiveVer < $installedVer)"
            }

            val apkCerts = extractCertDigests(archiveInfo)
            if (apkCerts.isEmpty()) return false to "APK has no signing certificate"
            val matches = apkCerts.any { it in installedCerts }
            if (matches) true to "Signing certificate matches installed app"
            else false to "APK signing certificate mismatch"
        } catch (e: Exception) {
            false to (e.message ?: "APK signature inspection failed")
        }
    }

    private fun extractLongVersionCode(info: android.content.pm.PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }

    private fun getPackageInfoCompat(pm: PackageManager, packageName: String): android.content.pm.PackageInfo {
        @Suppress("DEPRECATION")
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        return if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, flags)
        }
    }

    private fun extractCertDigests(info: android.content.pm.PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            val si = info.signingInfo ?: return emptySet()
            if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
        } else {
            @Suppress("DEPRECATION")
            info.signatures
        } ?: return emptySet()

        return sigs.map { computeSha256Hex(it.toByteArray()) }.toSet()
    }
}
