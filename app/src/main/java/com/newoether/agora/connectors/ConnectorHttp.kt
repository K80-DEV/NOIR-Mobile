package com.newoether.agora.connectors

import com.newoether.agora.api.HttpClient
import com.newoether.agora.connectors.ConnectorException.Kind
import com.newoether.agora.sync.noir.NoirSyncApi
import java.io.IOException
import java.security.GeneralSecurityException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

internal class ConnectorReply(val status: Int, val body: ByteArray, val headers: List<Pair<String, String>> = emptyList()) {
    fun header(name: String): String? = headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second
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
        /** The service chose this address, so it must not lead into the home network. */
        outside: Boolean = false,
    ): ConnectorReply {
        try {
            HttpClient.guardCleartextCredentials(url.toString(), mapOf("Authorization" to "x"))
        } catch (failure: Exception) {
            throw ConnectorException(Kind.ADDRESS, "Error: $service needs an https address outside the local network.")
        }
        // OkHttp looks up names only, so an address in numbers is checked here.
        if (outside && url.host.let { ':' in it || it.last().isDigit() } && !isOutside(InetAddress.getByName(url.host))) {
            throw ConnectorException(Kind.ADDRESS, "Error: $service named an address inside the local network. It was not opened.")
        }
        val request = Request.Builder().url(url).header("User-Agent", "NOIR").method(method, body)
        headers.forEach { (name, value) -> request.header(name, value) }
        val plain = client().newBuilder().apply { if (outside) dns(OutsideDns) }.followRedirects(false).followSslRedirects(false)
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
                        ConnectorReply(it.code, source.readByteArray(), it.headers.toList())
                    }
                }
                if (waiting.isActive) result.fold(waiting::resume, waiting::resumeWithException)
            }
        })
    }

    /** Home Assistant's WebSocket: one command and its answer. */
    suspend fun socket(service: String, address: String, token: String, message: JsonObject, certificate: String): JsonElement {
        val url = ("http" + address.removePrefix("ws")).toHttpUrlOrNull() ?: throw ConnectorException(Kind.ADDRESS, "Error: the address is not valid.")
        try {
            HttpClient.guardCleartextCredentials(url.toString(), mapOf("Authorization" to "x"))
        } catch (_: Exception) {
            throw ConnectorException(Kind.ADDRESS, "Error: $service needs an https address outside the local network.")
        }
        val plain = client().newBuilder().followRedirects(false).followSslRedirects(false).build()
        val chosen = if (certificate.isEmpty() || !url.isHttps) plain else NoirSyncApi.pinned(plain, url.host, Base64.getDecoder().decode(certificate))
        val answer = CompletableDeferred<JsonElement>()
        fun lost(why: String) = answer.completeExceptionally(ConnectorException(Kind.UNREACHABLE, "Error: no answer from $service ($why)."))
        val line = chosen.newWebSocket(Request.Builder().url(url).header("User-Agent", "NOIR").build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val said = try { Json.parseToJsonElement(text) } catch (_: SerializationException) { null }
                when (said["type"].text) {
                    "auth_required" -> webSocket.send(JsonObject(mapOf("type" to JsonPrimitive("auth"), "access_token" to JsonPrimitive(token))).toString())
                    "auth_ok" -> webSocket.send(JsonObject(message + ("id" to JsonPrimitive(1))).toString())
                    "auth_invalid" -> answer.completeExceptionally(ConnectorException(Kind.REFUSED, "Error: $service did not accept the token."))
                    "result" -> if (said["id"].text == "1") answer.complete(said!!)
                }
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { lost("closed") }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { lost(t.javaClass.simpleName) }
        })
        try {
            return withTimeoutOrNull(60_000) { answer.await() } ?: throw ConnectorException(Kind.UNREACHABLE, "Error: no answer from $service (timed out).")
        } finally {
            line.cancel()
        }
    }

    private object OutsideDns : Dns {
        override fun lookup(hostname: String): List<InetAddress> = Dns.SYSTEM.lookup(hostname).onEach {
            if (!isOutside(it)) throw UnknownHostException("not outside")
        }
    }

    companion object {
        /** Neither this phone nor a home network nor a VPN such as Tailscale, which uses 100.64.0.0/10. */
        fun isOutside(address: InetAddress): Boolean {
            val bytes = address.address.map { it.toInt() and 0xff }
            return !(address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress || address.isAnyLocalAddress ||
                address.isMulticastAddress || bytes.size == 16 && bytes[0] and 0xfe == 0xfc || bytes.size == 4 && (bytes[0] == 0 || bytes[0] == 100 && bytes[1] in 64..127))
        }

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
