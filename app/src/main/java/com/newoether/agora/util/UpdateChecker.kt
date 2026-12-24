package com.newoether.agora.util

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class UpdateInfo(
    val version: String,
    val url: String,
    val body: String,
    /** The file to install, or null if the release has none. */
    val apk: UpdateApk? = null,
    val publishedAt: Long = 0,
    /** Marked with "[security]" in the title or the notes. */
    val security: Boolean = false,
)

data class UpdateApk(val url: String, val size: Long, val sha256: String?)

object UpdateChecker {
    private val client = com.newoether.agora.api.HttpClient.client.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class GitHubRelease(
        val tag_name: String,
        val html_url: String,
        val body: String? = null,
        val draft: Boolean = false,
        val name: String? = null,
        val published_at: String? = null,
        val assets: List<GitHubAsset> = emptyList(),
    )

    @Serializable
    private data class GitHubAsset(
        val name: String = "",
        val state: String = "",
        val size: Long = 0,
        val digest: String? = null,
        val browser_download_url: String = "",
    )

    /**
     * Check GitHub for a newer release. Returns [UpdateInfo] if an update is available,
     * or null if the current version is up-to-date or the check fails.
     */
    suspend fun check(currentVersion: String): UpdateInfo? = newer(currentVersion).firstOrNull()

    /** All newer releases, the newest first. Empty if there is none or the check fails. */
    suspend fun newer(currentVersion: String): List<UpdateInfo> = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url("https://api.github.com/repos/K80-DEV/NOIR-Mobile/releases?per_page=30")
                .header("Accept", "application/vnd.github+json")
                .build()

            val body = client.executeWithNetworkRetry(request) { response ->
                if (response.isSuccessful) response.body.string() else null
            } ?: return@withContext emptyList()

            parseAll(body, currentVersion)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Early versions are offered to those who run one. */
    private fun newer(releases: List<GitHubRelease>, currentVersion: String): List<UpdateInfo> = releases
        .filter { !it.draft && (isEarly(currentVersion) || !isEarly(it.tag_name)) }
        .filter { compareVersions(it.tag_name, currentVersion) > 0 }
        .sortedWith { a, b -> compareVersions(b.tag_name, a.tag_name) }
        .map { release ->
            UpdateInfo(
                version = number(release.tag_name),
                url = release.html_url,
                body = release.body.orEmpty(),
                apk = apk(release.assets),
                publishedAt = runCatching { java.time.Instant.parse(release.published_at).toEpochMilli() }.getOrDefault(0),
                security = listOf(release.name, release.body).any { it.orEmpty().contains("[security]", ignoreCase = true) },
            )
        }

    /** Only a file from a release page of GitHub. Builds for tests, the Play Store or PCs are left out. */
    private fun apk(assets: List<GitHubAsset>): UpdateApk? = assets
        .filter { it.state == "uploaded" && it.size in 1..MAX_APK_BYTES && it.name.endsWith(".apk", ignoreCase = true) }
        .filter { asset -> listOf("debug", "play", "x86").none { asset.name.contains(it, ignoreCase = true) } }
        .filter { it.browser_download_url.startsWith("https://github.com/") }
        .let { fitting -> fitting.firstOrNull { it.name.contains("arm64", ignoreCase = true) } ?: fitting.firstOrNull() }
        ?.let { UpdateApk(it.browser_download_url, it.size, it.digest?.takeIf(SHA256::matches)?.substringAfter(':')?.lowercase()) }

    private val SHA256 = Regex("sha256:[0-9a-fA-F]{64}")
    private const val MAX_APK_BYTES = 2_000_000_000L

    internal fun parseAll(releases: String, currentVersion: String): List<UpdateInfo> =
        newer(json.decodeFromString<List<GitHubRelease>>(releases), currentVersion)

    internal fun parse(releases: String, currentVersion: String): UpdateInfo? = parseAll(releases, currentVersion).firstOrNull()

    /**
     * Positive if [a] is newer than [b]. "0.2.0-alpha" is older than "0.2.0", and "0.2.0-alpha.2" is
     * between them. Anything before the first digit is ignored, as in "noir-v0.2.0".
     */
    internal fun compareVersions(a: String, b: String): Int {
        val (mainA, earlyA) = split(a)
        val (mainB, earlyB) = split(b)
        val main = comparePart(mainA, mainB)
        return when {
            main != 0 -> main
            earlyA.isEmpty() || earlyB.isEmpty() -> earlyB.length.compareTo(earlyA.length)
            else -> comparePart(earlyA, earlyB)
        }
    }

    private fun number(version: String) = version.dropWhile { !it.isDigit() }

    private fun isEarly(version: String) = split(version).second.isNotEmpty()

    private fun split(version: String) = number(version).let { it.substringBefore('-') to it.substringAfter('-', "") }

    private fun comparePart(a: String, b: String): Int {
        val partsA = a.split('.')
        val partsB = b.split('.')
        for (i in 0 until maxOf(partsA.size, partsB.size)) {
            val textA = partsA.getOrElse(i) { "0" }
            val textB = partsB.getOrElse(i) { "0" }
            val numberA = textA.toIntOrNull()
            val numberB = textB.toIntOrNull()
            val order = if (numberA != null && numberB != null) numberA.compareTo(numberB) else textA.compareTo(textB)
            if (order != 0) return order
        }
        return 0
    }
}
