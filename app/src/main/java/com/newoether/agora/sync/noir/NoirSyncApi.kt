package com.newoether.agora.sync.noir

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.CertificatePinner
import okhttp3.ConnectionSpec
import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import java.util.concurrent.TimeUnit

@Serializable
internal data class NoirMessage(val role: String, val text: String)

@Serializable
internal data class NoirThread(val id: String, val title: String, val revision: String, val messages: List<NoirMessage>)

@Serializable
internal data class NoirConversation(val id: String, val title: String, val revision: String? = null)

@Serializable
internal data class NoirArchiveRevision(
    val revision: String,
    val operation: String? = null,
    /** NOIR added its own changes to the upload, so the phone still has to fetch the result. */
    val merged: Boolean = false,
)

@Serializable
private data class NoirPieceNames(val pieces: List<String>)

@Serializable
private data class NoirMissing(val missing: List<String>)

@Serializable
internal data class NoirPage(val account: String, val items: List<NoirConversation>, val next: String? = null)

@Serializable
private data class NoirCredentials(val username: String, val password: String)

@Serializable
private data class NoirAppend(val base: String?, val title: String, val append: List<NoirMessage>)

@Serializable
private data class NoirAppendResult(val count: Int)

@Serializable
private data class NoirError(val error: String)

internal class NoirHttpException(val status: Int, message: String) : IOException(message)

internal class NoirSyncApi private constructor(
    private val base: HttpUrl,
    private val client: OkHttpClient,
) {
    val address: String get() = base.toString()
    private var session: Cookie? = null

    private fun url(path: String, param: Pair<String, String>?): HttpUrl = base.newBuilder()
        .addPathSegments(path)
        .apply { if (param != null) addQueryParameter(param.first, param.second) }
        .build()

    private suspend fun call(path: String, param: Pair<String, String>? = null, body: String? = null): String =
        withContext(Dispatchers.IO) {
            val target = url(path, param)
            val request = Request.Builder().url(target).apply {
                session?.takeIf { it.matches(target) }?.let { header("Cookie", "${it.name}=${it.value}") }
                if (body != null) post(body.toRequestBody(jsonType))
                header("Accept", "application/json")
                // A directly connected NOIR daemon closes its HTTP/1.0 socket after each reply.
                header("Connection", "close")
            }.build()
            client.newCall(request).execute().use { response ->
                val source = response.body.source()
                val limit = if (path.endsWith("/library")) libraryLimit else responseLimit
                if (source.request(limit + 1)) throw IOException("NOIR returned too much data.")
                val text = source.readUtf8()
                if (!response.isSuccessful) {
                    val error = runCatching { json.decodeFromString<NoirError>(text).error }.getOrNull()
                    val message = when {
                        response.isRedirect -> "Use the final HTTPS URL for your NOIR server."
                        response.code == 404 && path.endsWith("/transport") -> "This NOIR server does not have mobile sync enabled."
                        response.code == 401 -> "NOIR rejected the sign-in or the session expired."
                        else -> error ?: "NOIR returned HTTP ${response.code}."
                    }
                    throw NoirHttpException(response.code, message)
                }
                if (path == "api/login") {
                    session = Cookie.parseAll(target, response.headers).firstOrNull { it.name == "cairn-session" }
                        ?: throw IOException("NOIR did not return a session cookie.")
                }
                text
            }
        }

    suspend fun signIn(username: String, password: String): NoirPage {
        call("$syncPath/transport")
        call("api/login", body = json.encodeToString(NoirCredentials(username, password)))
        return list()
    }

    suspend fun signOut() {
        try {
            call("api/logout", body = "{}")
        } finally {
            session = null
        }
    }

    suspend fun list(after: String? = null): NoirPage =
        json.decodeFromString(call("$syncPath/conversations", after?.let { "after" to it }))

    suspend fun thread(id: String): NoirThread? = try {
        json.decodeFromString(call("$syncPath/thread", "id" to id))
    } catch (failure: NoirHttpException) {
        if (failure.status == 404) null else throw failure
    }

    suspend fun append(id: String, base: String?, title: String, messages: List<NoirMessage>): Int =
        json.decodeFromString<NoirAppendResult>(
            call("$syncPath/thread", "id" to id, json.encodeToString(NoirAppend(base, title, messages))),
        ).count

    suspend fun library(): NoirLibrarySnapshot = json.decodeFromString(call("$syncPath/library"))

    suspend fun patchLibrary(patch: NoirLibraryPatch) {
        call("$syncPath/library", body = json.encodeToString(patch))
    }

    suspend fun archiveState(id: String): NoirArchiveRevision? = withContext(Dispatchers.IO) {
        val target = url("$syncPath/archive", "id" to id).newBuilder()
            .addQueryParameter("peek", "1").build()
        client.newCall(archiveRequest(target).build()).execute().use { response ->
            if (response.code == 404) return@withContext null
            archiveError(response)
            json.decodeFromString<NoirArchiveRevision>(response.body.string())
        }
    }

    /** The current chat on NOIR. With [native], branches that only exist in older syncs are left out. */
    suspend fun manifest(id: String, native: Boolean): Pair<String, NoirManifest> = withContext(Dispatchers.IO) {
        val target = url("$syncPath/archive", "id" to id).newBuilder()
            .apply { if (native) addQueryParameter("native", "1") }.build()
        client.newCall(archiveRequest(target).build()).execute().use { response ->
            archiveError(response)
            val revision = response.header("ETag")?.trim('"')
                ?: throw IOException("NOIR did not supply an archive revision.")
            revision to json.decodeFromString<NoirManifest>(response.body.string())
        }
    }

    /**
     * Saves the chat described by [manifest]. NOIR merges its own changes since [baseRevision]
     * when they do not conflict, and answers with HTTP 412 when they do.
     */
    suspend fun commit(id: String, baseRevision: String?, operation: String, manifest: NoirManifest) =
        withContext(Dispatchers.IO) {
            val target = url("$syncPath/archive", "id" to id)
            val request = archiveRequest(target).header("X-Noir-Sync-Base", baseRevision ?: "new")
                .header("X-Noir-Sync-Operation", operation)
                .post(json.encodeToString(manifest).toRequestBody(jsonType)).build()
            client.newCall(request).execute().use { response ->
                archiveError(response)
                json.decodeFromString<NoirArchiveRevision>(response.body.string())
            }
        }

    /** Returns the pieces that NOIR does not have yet. */
    suspend fun missingPieces(hashes: Collection<String>): Set<String> = hashes.chunked(planBatch).flatMapTo(mutableSetOf()) {
        val reply = pieceCall("plan", json.encodeToString(NoirPieceNames(it)).toRequestBody(jsonType))
        json.decodeFromString<NoirMissing>(reply.decodeToString()).missing
    }

    suspend fun storePieces(frames: ByteArray) {
        pieceCall("store", frames.toRequestBody(binaryType))
    }

    suspend fun fetchPieces(hashes: List<String>): ByteArray =
        pieceCall("fetch", json.encodeToString(NoirPieceNames(hashes)).toRequestBody(jsonType))

    /** Repeating a piece request is harmless, so a dropped connection is retried. */
    private suspend fun pieceCall(action: String, body: okhttp3.RequestBody): ByteArray = withContext(Dispatchers.IO) {
        var attempt = 0
        while (true) {
            try {
                val request = archiveRequest(url("$syncPath/pieces/$action", null)).post(body).build()
                return@withContext client.newCall(request).execute().use { response ->
                    archiveError(response)
                    response.body.bytes()
                }
            } catch (failure: IOException) {
                if (failure is NoirHttpException || ++attempt == 3) throw failure
                kotlinx.coroutines.delay(attempt * 1000L)
            }
        }
        @Suppress("UNREACHABLE_CODE")
        error("unreachable")
    }

    private fun archiveRequest(target: HttpUrl): Request.Builder = Request.Builder().url(target).apply {
        session?.takeIf { it.matches(target) }?.let { header("Cookie", "${it.name}=${it.value}") }
        header("Connection", "close")
    }

    private fun archiveError(response: okhttp3.Response) {
        if (response.isSuccessful) return
        val error = runCatching {
            json.decodeFromString<NoirError>(response.peekBody(8192).string()).error
        }.getOrNull()
        throw NoirHttpException(response.code, error ?: "NOIR returned HTTP ${response.code}.")
    }

    companion object {
        private const val syncPath = "api/mobile-sync/v1"
        private const val responseLimit = 7L * 1024 * 1024
        private const val libraryLimit = 24L * 1024 * 1024
        private const val planBatch = 50_000
        private val binaryType = "application/octet-stream".toMediaType()
        private val jsonType = "application/json; charset=utf-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }
        private val defaults = OkHttpClient.Builder()
            .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            // Pieces keep each transfer small. NOIR may need minutes to save a very long chat.
            .writeTimeout(60, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.MINUTES)
            .build()

        fun connect(address: String, serverCertificate: ByteArray): NoirSyncApi {
            val url = address.trim().toHttpUrlOrNull()
            require(url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty() &&
                url.query == null && url.fragment == null) { "Enter a NOIR HTTPS URL, including its path prefix if used." }
            val normalized = url.newBuilder().apply {
                if (!url.encodedPath.endsWith('/')) addPathSegment("")
            }.build()
            val certificate = CertificateFactory.getInstance("X.509")
                .generateCertificate(serverCertificate.inputStream()) as X509Certificate
            require(certificate.basicConstraints < 0) { "Choose the NOIR server certificate, rather than its CA certificate." }
            certificate.checkValidity()

            val roots = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, null)
                setCertificateEntry("noir-daemon", certificate)
            }
            val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
                init(roots)
            }
            val trust = factory.trustManagers.filterIsInstance<X509TrustManager>().single()
            val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
            val pin = CertificatePinner.Builder()
                .add(normalized.host, CertificatePinner.pin(certificate))
                .build()
            val client = defaults.newBuilder().sslSocketFactory(tls.socketFactory, trust)
                .certificatePinner(pin)
                .build()
            return NoirSyncApi(normalized, client)
        }
    }
}
