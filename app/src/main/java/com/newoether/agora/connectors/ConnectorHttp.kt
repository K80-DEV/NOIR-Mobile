package com.newoether.agora.connectors

import com.newoether.agora.api.HttpClient
import com.newoether.agora.connectors.ConnectorException.Kind
import com.newoether.agora.sync.noir.NoirSyncApi
import java.io.IOException
import java.security.GeneralSecurityException
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response

internal class ConnectorReply(val status: Int, val body: ByteArray) {
    val ok get() = status in 200..299
    val text get() = body.toString(Charsets.UTF_8)

    /** Null if the answer is not JSON, for example the page of a login portal. */
    fun json(): JsonElement? = try { Json.parseToJsonElement(text) } catch (_: SerializationException) { null }
}

/**
 * Requests that carry the user's tokens. A redirect is never followed, because it could lead the
 * token elsewhere, and a token never goes over plain http to a host outside the local network.
 */
internal class ConnectorHttp(
    private val client: () -> OkHttpClient = { HttpClient.client },
    private val limit: Long = 8L * 1024 * 1024,
) {
    suspend fun send(
        service: String,
        url: HttpUrl,
        headers: Map<String, String> = emptyMap(),
        method: String = "GET",
        body: RequestBody? = null,
        certificate: String = "",
        /** One-time codes and rotating tokens must not be sent twice. */
        repeatable: Boolean = true,
    ): ConnectorReply {
        try {
            HttpClient.guardCleartextCredentials(url.toString(), mapOf("Authorization" to "x"))
        } catch (failure: Exception) {
            throw ConnectorException(Kind.ADDRESS, "Error: $service needs an https address outside the local network.")
        }
        val request = Request.Builder().url(url).header("User-Agent", "NOIR").method(method, body)
        headers.forEach { (name, value) -> request.header(name, value) }
        val plain = client().newBuilder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(repeatable).callTimeout(60, TimeUnit.SECONDS).build()
        return try {
            val chosen = if (certificate.isEmpty() || !url.isHttps) plain
            else NoirSyncApi.pinned(plain, url.host, Base64.getDecoder().decode(certificate))
            chosen.newCall(request.build()).read(service)
        } catch (known: ConnectorException) {
            throw known
        } catch (_: GeneralSecurityException) {
            throw ConnectorException(Kind.UNREACHABLE, "Error: the certificate of $service has expired. Connect it again in the settings.")
        } catch (failure: IOException) {
            throw ConnectorException(Kind.UNREACHABLE, "Error: could not reach $service (${failure.javaClass.simpleName}).")
        }
    }

    private suspend fun Call.read(service: String): ConnectorReply = suspendCancellableCoroutine { waiting ->
        waiting.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (waiting.isActive) waiting.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        val source = it.body.source()
                        if (source.request(limit + 1)) {
                            throw ConnectorException(Kind.OTHER, "Error: the answer of $service is larger than ${limit / 1048576} MB.")
                        }
                        ConnectorReply(it.code, source.readByteArray())
                    }
                }
                if (waiting.isActive) result.fold(waiting::resume, waiting::resumeWithException)
            }
        })
    }

    companion object {
        /** The address of a user's own server, which may have a path but no login or query. */
        fun address(typed: String): HttpUrl {
            val text = typed.trim()
            val url = (if ("://" in text) text else "https://$text").toHttpUrlOrNull()
            if (url == null || url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) {
                throw ConnectorException(Kind.ADDRESS, "Error: the address is not valid.")
            }
            return url
        }

        fun basic(user: String, password: String): String =
            "Basic " + Base64.getEncoder().encodeToString("$user:$password".toByteArray())
    }
}

internal operator fun JsonElement?.get(key: String): JsonElement? = (this as? JsonObject)?.get(key)
internal val JsonElement?.items: List<JsonElement> get() = (this as? JsonArray).orEmpty()

/** The value as text, also for numbers and yes/no. */
internal val JsonElement?.text: String? get() = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
