package com.puptracker.app.updates

enum class ReleaseChannel(val id: String, val label: String) {
    STABLE("stable", "Stable"),
    BETA("beta", "Beta"),
    DEV("dev", "Dev");

    companion object {
        fun fromId(id: String?): ReleaseChannel =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: STABLE
    }
}

enum class UpdateInterval(val id: String, val label: String, val periodMs: Long) {
    MANUAL("manual", "Manual", 0L),
    HOURS_12("12h", "Every 12h", 12L * 3_600_000L),
    DAILY("daily", "Daily", 24L * 3_600_000L),
    WEEKLY("weekly", "Weekly", 7L * 86_400_000L);

    companion object {
        fun fromId(id: String?): UpdateInterval =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: DAILY
    }
}

enum class TargetPlatform(val id: String) {
    ANDROID("android"),
    WINDOWS("windows"),
    LINUX("linux")
}

data class PlatformArtifact(
    val platform: TargetPlatform,
    val fileName: String,
    val sha256: String,
    val sizeBytes: Long,
    val minOs: String = "",
    val rollbackSupported: Boolean = false
)

data class ReleaseManifest(
    val version: String,
    val versionCode: Int,
    val channel: ReleaseChannel,
    val publishedAt: String,
    val releaseNotes: String,
    val artifacts: List<PlatformArtifact>,
    val canonicalBytes: ByteArray = ByteArray(0),
    val signatureB64: String = ""
)

data class GitHubAssetInfo(
    val id: Long,
    val name: String,
    val sizeBytes: Long,
    val apiDownloadUrl: String
)

data class GitHubReleaseInfo(
    val tagName: String,
    val name: String,
    val body: String,
    val prerelease: Boolean,
    val draft: Boolean,
    val htmlUrl: String,
    val publishedAt: String,
    val assets: List<GitHubAssetInfo>
)

data class VerificationReport(
    val fileName: String = "",
    val sha256Actual: String = "",
    val checksumExpected: String = "",
    val checksumPassed: Boolean = false,
    val signatureChecked: Boolean = false,
    val signaturePassed: Boolean = false,
    val packageCertChecked: Boolean = false,
    val packageCertPassed: Boolean = false,
    val versionNewer: Boolean = false,
    val verifiedFilePath: String = "",
    val summary: String = ""
) {
    val allVerified: Boolean
        get() = checksumPassed &&
            (!signatureChecked || signaturePassed) &&
            (!packageCertChecked || packageCertPassed)
}

data class UpdateConfig(
    val repoSlug: String = "",
    val channel: ReleaseChannel = ReleaseChannel.STABLE,
    val interval: UpdateInterval = UpdateInterval.DAILY,
    val signingPubKeyB64: String = "",
    val hasToken: Boolean = false,
    val hasLocalTokenOverride: Boolean = false,
    val bundledTokenPresent: Boolean = false,
    val lastCheckedAtMs: Long = 0L
)

data class UpdateUiStatus(
    val config: UpdateConfig = UpdateConfig(),
    val currentVersion: String = "",
    val currentVersionCode: Int = 0,
    val busy: Boolean = false,
    val progress: Float = 0f,
    val statusText: String = "Configure a private owner/repo & fine-grained token to check releases.",
    val errorText: String = "",
    val availableRelease: GitHubReleaseInfo? = null,
    val manifest: ReleaseManifest? = null,
    val verification: VerificationReport? = null,
    val manifestRollbackCount: Int = 0
)
