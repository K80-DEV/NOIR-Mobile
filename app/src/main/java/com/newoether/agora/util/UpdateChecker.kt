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
    val body: String
)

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
    )

    /**
     * Check GitHub for a newer release. Returns [UpdateInfo] if an update is available,
     * or null if the current version is up-to-date or the check fails.
     */
    suspend fun check(currentVersion: String): UpdateInfo? = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url("https://api.github.com/repos/K80-DEV/NOIR-Mobile/releases?per_page=30")
                .header("Accept", "application/vnd.github+json")
                .build()

            val body = client.executeWithNetworkRetry(request) { response ->
                if (response.isSuccessful) response.body.string() else null
            } ?: return@withContext null

            parse(body, currentVersion)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    /** Early versions are offered to those who run one. */
    private fun newest(releases: List<GitHubRelease>, currentVersion: String): UpdateInfo? = releases
        .filter { !it.draft && (isEarly(currentVersion) || !isEarly(it.tag_name)) }
        .maxWithOrNull { a, b -> compareVersions(a.tag_name, b.tag_name) }
        ?.takeIf { compareVersions(it.tag_name, currentVersion) > 0 }
        ?.let { UpdateInfo(number(it.tag_name), it.html_url, it.body.orEmpty()) }

    internal fun parse(releases: String, currentVersion: String): UpdateInfo? =
        newest(json.decodeFromString(releases), currentVersion)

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
