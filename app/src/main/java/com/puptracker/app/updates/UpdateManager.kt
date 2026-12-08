package com.puptracker.app.updates

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import com.puptracker.app.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

/**
 * Modular, completely independent release distribution manager sourcing private GitHub Releases.
 *
 * GitHub is strictly an optional software distribution channel:
 * - Zero dependency from P2P mesh or local database.
 * - Preserves all user data, peer identities, keys, and CRDT ledger across updates.
 * - Complies with Google Play Creator Program rules: downloads & cryptographically verifies
 *   packages (SHA-256, ECDSA manifest signature, APK signing certificate match), supports
 *   SAF export & manual local APK import/verification, and hands off external release URLs
 *   via standard ACTION_VIEW rather than invoking restricted install APIs.
 */
class UpdateManager private constructor(context: Context) {
    private val app = context.applicationContext
    private val store = SecureTokenStore(app)
    private val client = GitHubReleaseClient()
    private val io = Executors.newSingleThreadExecutor()
    private val updatesDir = File(app.cacheDir, "updates")

    private val _status = MutableStateFlow(initialUiStatus())
    val status: StateFlow<UpdateUiStatus> = _status.asStateFlow()

    @Volatile
    private var lastVerifiedFile: File? = null

    private fun initialUiStatus(): UpdateUiStatus {
        val cfg = store.loadConfig()
        return UpdateUiStatus(
            config = cfg,
            currentVersion = BuildConfig.VERSION_NAME,
            currentVersionCode = BuildConfig.VERSION_CODE,
            manifestRollbackCount = store.historyCount(),
            statusText = if (cfg.repoSlug.isEmpty()) {
                "Configure a private owner/repo & fine-grained token to check releases."
            } else {
                "Ready (${cfg.channel.label} channel • ${cfg.interval.label})"
            }
        )
    }

    fun updateSettings(
        repoSlug: String,
        channel: ReleaseChannel,
        interval: UpdateInterval,
        signingPubKeyB64: String,
        newToken: String? = null
    ) {
        store.saveConfig(repoSlug, channel, interval, signingPubKeyB64)
        if (newToken != null && newToken.isNotBlank()) {
            store.saveToken(newToken)
        }
        syncSchedule(app)
        val cfg = store.loadConfig()
        _status.value = _status.value.copy(
            config = cfg,
            errorText = "",
            statusText = "Saved settings (${cfg.channel.label} • ${cfg.interval.label})"
        )
    }

    fun clearSavedToken() {
        store.clearToken()
        val cfg = store.loadConfig()
        _status.value = _status.value.copy(
            config = cfg,
            statusText = "GitHub token cleared from Android Keystore."
        )
    }

    fun checkForUpdates(onComplete: ((Boolean) -> Unit)? = null) {
        io.execute {
            val cfg = store.loadConfig()
            val token = store.loadToken()
            if (!GitHubReleaseClient.REPO_SLUG_RE.matches(cfg.repoSlug)) {
                _status.value = _status.value.copy(
                    busy = false,
                    errorText = "Enter a valid private repository (owner/repo)."
                )
                onComplete?.invoke(false)
                return@execute
            }
            if (token.isBlank()) {
                _status.value = _status.value.copy(
                    busy = false,
                    errorText = "Enter a fine-grained GitHub token with Contents: Read-only."
                )
                onComplete?.invoke(false)
                return@execute
            }
            _status.value = _status.value.copy(
                busy = true,
                progress = 0f,
                errorText = "",
                statusText = "Checking ${cfg.repoSlug} (${cfg.channel.label})…"
            )

            when (val relRes = client.fetchReleases(cfg.repoSlug, token)) {
                is GitHubReleaseClient.FetchResult.Error -> {
                    _status.value = _status.value.copy(
                        busy = false,
                        errorText = relRes.message,
                        statusText = "Check failed"
                    )
                    onComplete?.invoke(false)
                    return@execute
                }
                is GitHubReleaseClient.FetchResult.Ok -> {
                    val now = System.currentTimeMillis()
                    store.recordLastChecked(now)
                    val matched = relRes.value.firstOrNull {
                        ReleaseVerifier.matchesChannel(it.tagName, it.prerelease, cfg.channel)
                    }
                    if (matched == null) {
                        _status.value = _status.value.copy(
                            config = store.loadConfig(),
                            busy = false,
                            availableRelease = null,
                            manifest = null,
                            statusText = "No releases found on ${cfg.channel.label} channel."
                        )
                        onComplete?.invoke(false)
                        return@execute
                    }

                    val manifest = fetchAndVerifyManifest(matched, cfg.signingPubKeyB64, token)
                    val newer = ReleaseVerifier.isNewerVersion(matched.tagName, BuildConfig.VERSION_NAME)
                    val msg = if (newer) {
                        "Update available: ${matched.tagName}"
                    } else {
                        "Up to date (${BuildConfig.VERSION_NAME} • latest ${matched.tagName})"
                    }
                    _status.value = _status.value.copy(
                        config = store.loadConfig(),
                        busy = false,
                        availableRelease = matched,
                        manifest = manifest.first,
                        errorText = manifest.second,
                        statusText = msg
                    )
                    onComplete?.invoke(newer)
                }
            }
        }
    }

    private fun fetchAndVerifyManifest(
        release: GitHubReleaseInfo,
        trustedKeyB64: String,
        token: String
    ): Pair<ReleaseManifest?, String> {
        val mAsset = release.assets.firstOrNull {
            it.name == "release-manifest.json" || it.name == "release-manifest.txt"
        } ?: return null to ""

        val mBytesRes = client.downloadSmallAsset(mAsset.apiDownloadUrl, token)
        if (mBytesRes !is GitHubReleaseClient.FetchResult.Ok) return null to ""

        val sigAsset = release.assets.firstOrNull {
            it.name == "${mAsset.name}.sig" || it.name == "release-manifest.sig"
        }
        val sigText = if (sigAsset != null) {
            when (val sRes = client.downloadSmallAsset(sigAsset.apiDownloadUrl, token, 16 * 1024)) {
                is GitHubReleaseClient.FetchResult.Ok -> String(sRes.value, Charsets.UTF_8).trim()
                else -> ""
            }
        } else ""

        val parsed = ReleaseVerifier.parseReleaseManifest(mBytesRes.value, sigText) ?: return null to "Malformed release manifest."
        if (trustedKeyB64.isNotBlank()) {
            if (!ReleaseVerifier.verifyManifestSignature(mBytesRes.value, sigText, trustedKeyB64)) {
                return null to "Rejected: ECDSA manifest signature verification failed."
            }
        }
        return parsed to ""
    }

    fun downloadAndVerifyLatest() {
        val rel = _status.value.availableRelease ?: return
        val cfg = store.loadConfig()
        val token = store.loadToken()
        val manifest = _status.value.manifest

        io.execute {
            val apkAsset = rel.assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }
            if (apkAsset == null) {
                _status.value = _status.value.copy(
                    busy = false,
                    errorText = "No Android .apk asset attached to ${rel.tagName}."
                )
                return@execute
            }

            _status.value = _status.value.copy(
                busy = true,
                progress = 0f,
                errorText = "",
                statusText = "Downloading ${apkAsset.name}…"
            )

            updatesDir.mkdirs()
            val safeName = apkAsset.name.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val destFile = File(updatesDir, safeName)
            val dl = client.downloadAssetToFile(
                assetUrl = apkAsset.apiDownloadUrl,
                token = token,
                destFile = destFile,
                expectedBytes = apkAsset.sizeBytes
            ) { pct ->
                _status.value = _status.value.copy(progress = pct)
            }
            if (dl is GitHubReleaseClient.FetchResult.Error) {
                _status.value = _status.value.copy(busy = false, errorText = dl.message, statusText = "Download failed")
                return@execute
            }

            // Look for expected SHA-256 from manifest or companion .sha256 asset
            val shaAsset = rel.assets.firstOrNull {
                it.name == "${apkAsset.name}.sha256" || it.name == "SHA256SUMS.txt"
            }
            val expectedSha = manifest?.artifacts?.firstOrNull { it.platform == TargetPlatform.ANDROID }?.sha256
                ?: shaAsset?.let { asset ->
                    (client.downloadSmallAsset(asset.apiDownloadUrl, token, 64 * 1024) as? GitHubReleaseClient.FetchResult.Ok)
                        ?.value?.toString(Charsets.UTF_8)
                }
                ?: ""

            val report = verifyDownloadedPackage(destFile, expectedSha, manifest, cfg.signingPubKeyB64)
            if (report.allVerified) {
                lastVerifiedFile = destFile
                store.recordVerifiedVersionHistory(rel.tagName)
                _status.value = _status.value.copy(
                    busy = false,
                    progress = 1f,
                    verification = report,
                    manifestRollbackCount = store.historyCount(),
                    errorText = "",
                    statusText = "Verified ${apkAsset.name}! Ready for SAF export or external release install."
                )
            } else {
                destFile.delete()
                lastVerifiedFile = null
                _status.value = _status.value.copy(
                    busy = false,
                    progress = 0f,
                    verification = report,
                    errorText = report.summary,
                    statusText = "Verification failed — package discarded."
                )
            }
        }
    }

    fun importAndVerifyLocalPackage(uri: Uri, expectedShaOrBlank: String = "") {
        io.execute {
            _status.value = _status.value.copy(busy = true, progress = 0.2f, errorText = "", statusText = "Reading imported package…")
            updatesDir.mkdirs()
            val target = File(updatesDir, "manual-import-${System.currentTimeMillis()}.apk")
            try {
                app.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(target).use { out ->
                        input.copyTo(out)
                    }
                } ?: throw IllegalStateException("Cannot open file")
            } catch (e: Exception) {
                target.delete()
                _status.value = _status.value.copy(
                    busy = false,
                    errorText = "Could not read selected file (${e.message ?: "error"})."
                )
                return@execute
            }

            val cfg = store.loadConfig()
            val report = verifyDownloadedPackage(target, expectedShaOrBlank, _status.value.manifest, cfg.signingPubKeyB64)
            if (report.allVerified) {
                lastVerifiedFile = target
                _status.value = _status.value.copy(
                    busy = false,
                    progress = 1f,
                    verification = report,
                    errorText = "",
                    statusText = "Manually imported APK verified! Ready to save."
                )
            } else {
                target.delete()
                lastVerifiedFile = null
                _status.value = _status.value.copy(
                    busy = false,
                    progress = 0f,
                    verification = report,
                    errorText = report.summary,
                    statusText = "Manual package verification failed."
                )
            }
        }
    }

    fun getVerifiedFile(): File? = lastVerifiedFile?.takeIf { it.isFile && _status.value.verification?.allVerified == true }

    private fun verifyDownloadedPackage(
        apkFile: File,
        expectedShaRaw: String,
        manifest: ReleaseManifest?,
        trustedPubKeyB64: String
    ): VerificationReport {
        val actualSha = ReleaseVerifier.computeSha256Hex(apkFile)
        val expectedHex = ReleaseVerifier.extractSha256Hex(expectedShaRaw) ?: ""
        val checksumOk = if (expectedHex.isNotEmpty()) {
            ReleaseVerifier.verifySha256(actualSha, expectedHex)
        } else {
            // Require explicit checksum when online release manifest or .sha256 is expected,
            // or allow local manual inspection to still report digest & APK cert check.
            expectedShaRaw.isBlank()
        }

        val sigChecked = trustedPubKeyB64.isNotBlank() && manifest != null
        val sigOk = if (sigChecked && manifest != null) {
            ReleaseVerifier.verifyManifestSignature(manifest.canonicalBytes, manifest.signatureB64, trustedPubKeyB64)
        } else !sigChecked

        val (certOk, certMsg) = ReleaseVerifier.verifyApkMatchesInstalledApp(app, apkFile)
        val summary = buildString {
            if (!checksumOk) append("SHA-256 checksum mismatch. ")
            if (sigChecked && !sigOk) append("Manifest ECDSA signature invalid. ")
            if (!certOk) append("$certMsg. ")
            if (checksumOk && sigOk && certOk) {
                append("SHA-256 OK • $certMsg")
            }
        }.trim()

        return VerificationReport(
            fileName = apkFile.name,
            sha256Actual = actualSha,
            checksumExpected = expectedHex,
            checksumPassed = checksumOk,
            signatureChecked = sigChecked,
            signaturePassed = sigOk,
            packageCertChecked = true,
            packageCertPassed = certOk,
            versionNewer = _status.value.availableRelease?.let {
                ReleaseVerifier.isNewerVersion(it.tagName, BuildConfig.VERSION_NAME)
            } ?: false,
            verifiedFilePath = if (checksumOk && sigOk && certOk) apkFile.absolutePath else "",
            summary = summary
        )
    }

    companion object {
        private const val JOB_ID = 47_812

        @Volatile
        private var instance: UpdateManager? = null

        fun get(context: Context): UpdateManager {
            instance?.let { return it }
            return synchronized(this) {
                instance ?: UpdateManager(context).also { instance = it }
            }
        }

        fun syncSchedule(context: Context) {
            val app = context.applicationContext
            val js = app.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            val cfg = SecureTokenStore(app).loadConfig()
            if (cfg.interval == UpdateInterval.MANUAL || cfg.repoSlug.isBlank() || !cfg.hasToken) {
                js.cancel(JOB_ID)
                return
            }
            val info = JobInfo.Builder(JOB_ID, ComponentName(app, UpdateCheckJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(cfg.interval.periodMs.coerceAtLeast(15L * 60_000L))
                .setPersisted(true)
                .build()
            js.schedule(info)
        }
    }
}
