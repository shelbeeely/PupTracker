package com.puptracker.app.updates

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * HTTPS client for private GitHub Releases and artifacts.
 *
 * Security guarantees:
 * - Strictly HTTPS only; rejects non-HTTPS URLs.
 * - Sends `Authorization: Bearer` exclusively to `api.github.com` and NEVER forwards the bearer token
 *   when GitHub redirects asset downloads to `objects.githubusercontent.com` / pre-signed CDN hosts.
 * - Maps expired auth (401/403), missing releases (404), and offline states cleanly.
 */
class GitHubReleaseClient {
    sealed interface FetchResult<out T> {
        data class Ok<T>(val value: T) : FetchResult<T>
        data class Error(val kind: ErrorKind, val message: String) : FetchResult<Nothing>
    }

    enum class ErrorKind {
        INVALID_CONFIG,
        AUTH_EXPIRED,
        NOT_FOUND,
        OFFLINE_OR_NETWORK,
        INVALID_DATA
    }

    fun fetchReleases(repoSlug: String, token: String): FetchResult<List<GitHubReleaseInfo>> {
        val cleanRepo = repoSlug.trim()
        if (!REPO_SLUG_RE.matches(cleanRepo)) {
            return FetchResult.Error(ErrorKind.INVALID_CONFIG, "Repository must be in owner/repo format.")
        }
        val url = "https://api.github.com/repos/$cleanRepo/releases?per_page=15"
        return when (val resp = getBytes(url, token, accept = "application/vnd.github+json")) {
            is FetchResult.Error -> resp
            is FetchResult.Ok -> {
                try {
                    val arr = JSONArray(String(resp.value, StandardCharsets.UTF_8))
                    val out = mutableListOf<GitHubReleaseInfo>()
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        if (o.optBoolean("draft", false)) continue
                        val assetsArr = o.optJSONArray("assets") ?: JSONArray()
                        val assets = mutableListOf<GitHubAssetInfo>()
                        for (j in 0 until assetsArr.length()) {
                            val a = assetsArr.optJSONObject(j) ?: continue
                            val assetId = a.optLong("id", 0L)
                            val aName = a.optString("name", "")
                            if (assetId > 0 && aName.isNotEmpty()) {
                                assets.add(
                                    GitHubAssetInfo(
                                        id = assetId,
                                        name = aName,
                                        sizeBytes = a.optLong("size", 0L),
                                        apiDownloadUrl = "https://api.github.com/repos/$cleanRepo/releases/assets/$assetId"
                                    )
                                )
                            }
                        }
                        out.add(
                            GitHubReleaseInfo(
                                tagName = o.optString("tag_name"),
                                name = o.optString("name").ifEmpty { o.optString("tag_name") },
                                body = o.optString("body"),
                                prerelease = o.optBoolean("prerelease", false),
                                draft = o.optBoolean("draft", false),
                                htmlUrl = o.optString("html_url"),
                                publishedAt = o.optString("published_at"),
                                assets = assets
                            )
                        )
                    }
                    FetchResult.Ok(out)
                } catch (e: Exception) {
                    FetchResult.Error(ErrorKind.INVALID_DATA, "Could not parse GitHub release list.")
                }
            }
        }
    }

    fun downloadSmallAsset(assetUrl: String, token: String, maxBytes: Int = 512 * 1024): FetchResult<ByteArray> {
        return getBytes(assetUrl, token, accept = "application/octet-stream", maxBytes = maxBytes)
    }

    fun downloadAssetToFile(
        assetUrl: String,
        token: String,
        destFile: File,
        expectedBytes: Long,
        onProgress: (Float) -> Unit
    ): FetchResult<File> {
        var conn: HttpURLConnection? = null
        val parent = destFile.parentFile ?: return FetchResult.Error(ErrorKind.INVALID_CONFIG, "Invalid destination")
        parent.mkdirs()
        val partFile = File(parent, "${destFile.name}.part")
        if (partFile.canonicalFile.parentFile != parent.canonicalFile) {
            return FetchResult.Error(ErrorKind.INVALID_CONFIG, "Blocked invalid path")
        }
        try {
            val resolved = openFollowingSafeRedirects(assetUrl, token, "application/octet-stream")
            if (resolved is FetchResult.Error) return resolved
            conn = (resolved as FetchResult.Ok).value
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: expectedBytes.coerceAtLeast(1L)
            var downloaded = 0L
            val buf = ByteArray(16_384)
            conn.inputStream.use { input ->
                FileOutputStream(partFile).use { out ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        downloaded += n
                        if (downloaded > MAX_PACKAGE_BYTES) {
                            throw IOException("Package exceeds 256 MB limit")
                        }
                        onProgress((downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                    }
                }
            }
            if (destFile.exists()) destFile.delete()
            if (!partFile.renameTo(destFile)) {
                partFile.delete()
                return FetchResult.Error(ErrorKind.INVALID_DATA, "Failed to finalize downloaded package.")
            }
            return FetchResult.Ok(destFile)
        } catch (e: Exception) {
            partFile.delete()
            return FetchResult.Error(
                ErrorKind.OFFLINE_OR_NETWORK,
                "Download interrupted (${e.message ?: "network error"})."
            )
        } finally {
            conn?.disconnect()
        }
    }

    private fun getBytes(
        urlStr: String,
        token: String,
        accept: String,
        maxBytes: Int = 2 * 1024 * 1024
    ): FetchResult<ByteArray> {
        var conn: HttpURLConnection? = null
        return try {
            val opened = openFollowingSafeRedirects(urlStr, token, accept)
            if (opened is FetchResult.Error) return opened
            conn = (opened as FetchResult.Ok).value
            val bytes = conn.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > maxBytes) throw IOException("Response too large")
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
            FetchResult.Ok(bytes)
        } catch (e: Exception) {
            FetchResult.Error(ErrorKind.OFFLINE_OR_NETWORK, "Offline or GitHub unreachable (${e.message ?: "error"}). Wait until back online.")
        } finally {
            conn?.disconnect()
        }
    }

    private fun openFollowingSafeRedirects(
        startUrl: String,
        token: String,
        accept: String
    ): FetchResult<HttpURLConnection> {
        var current = startUrl
        repeat(5) {
            val url = try {
                URL(current)
            } catch (_: Exception) {
                return FetchResult.Error(ErrorKind.INVALID_CONFIG, "Malformed URL")
            }
            if (!isTrustedDownloadUrl(url)) {
                return FetchResult.Error(ErrorKind.INVALID_CONFIG, "Untrusted endpoint blocked: ${url.host}")
            }
            val conn = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 12_000
                readTimeout = 20_000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "PupTracker-Android-Updater/1.0")
                setRequestProperty("Accept", accept)
                if (url.host.equals("api.github.com", ignoreCase = true)) {
                    setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                    if (token.isNotBlank()) {
                        setRequestProperty("Authorization", "Bearer ${token.trim()}")
                    }
                }
            }
            val code = conn.responseCode
            when (code) {
                in 200..299 -> return FetchResult.Ok(conn)
                HttpURLConnection.HTTP_MOVED_TEMP,
                HttpURLConnection.HTTP_MOVED_PERM,
                HttpURLConnection.HTTP_SEE_OTHER,
                307, 308 -> {
                    val loc = conn.getHeaderField("Location") ?: ""
                    conn.disconnect()
                    if (loc.isEmpty()) {
                        return FetchResult.Error(ErrorKind.INVALID_DATA, "Empty redirect location")
                    }
                    val nextUrl = try {
                        URL(url, loc)
                    } catch (_: Exception) {
                        return FetchResult.Error(ErrorKind.INVALID_CONFIG, "Malformed redirect URL")
                    }
                    if (!isTrustedDownloadUrl(nextUrl)) {
                        return FetchResult.Error(ErrorKind.INVALID_CONFIG, "Untrusted redirect host blocked: ${nextUrl.host}")
                    }
                    current = nextUrl.toString()
                }
                HttpURLConnection.HTTP_UNAUTHORIZED,
                HttpURLConnection.HTTP_FORBIDDEN -> {
                    conn.disconnect()
                    return FetchResult.Error(
                        ErrorKind.AUTH_EXPIRED,
                        "GitHub authentication expired or lacking 'Contents: Read-only' permission (HTTP $code)."
                    )
                }
                HttpURLConnection.HTTP_NOT_FOUND -> {
                    conn.disconnect()
                    return FetchResult.Error(
                        ErrorKind.NOT_FOUND,
                        "Repository or release not found (HTTP 404). Verify owner/repo and token access."
                    )
                }
                else -> {
                    conn.disconnect()
                    return FetchResult.Error(ErrorKind.OFFLINE_OR_NETWORK, "GitHub returned HTTP $code.")
                }
            }
        }
        return FetchResult.Error(ErrorKind.INVALID_DATA, "Too many redirects")
    }

    companion object {
        val REPO_SLUG_RE = Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")
        const val MAX_PACKAGE_BYTES = 256L * 1024L * 1024L
        private val EXACT_ALLOWED_HOSTS = setOf(
            "api.github.com",
            "github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
            "github-releases.githubusercontent.com",
            "codeload.github.com",
            "s3.amazonaws.com"
        )
        private val GITHUB_S3_ASSET_HOST_RE =
            Regex("^github-production-release-asset-[a-z0-9]+\\.s3\\.amazonaws\\.com$", RegexOption.IGNORE_CASE)

        fun isTrustedDownloadUrl(url: URL): Boolean {
            if (!url.protocol.equals("https", ignoreCase = true)) return false
            if (!url.userInfo.isNullOrEmpty()) return false
            if (url.port != -1 && url.port != 443) return false
            val host = url.host.orEmpty().lowercase()
            if (host.isEmpty()) return false
            return host in EXACT_ALLOWED_HOSTS || GITHUB_S3_ASSET_HOST_RE.matches(host)
        }
    }
}
