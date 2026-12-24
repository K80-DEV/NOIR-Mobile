package com.newoether.agora.connectors

import com.newoether.agora.connectors.ConnectorException.Kind
import java.net.URI
import java.time.ZoneId
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody

/** The way to one service, with the certificate that the user confirmed for it. */
internal class ConnectorConnection(
    private val service: ConnectorService, private val entry: ConnectorEntry, secret: String,
    private val http: ConnectorHttp, private val zone: ZoneId,
) : ConnectorLine {
    /** Where the service itself lives. Everything else is an address that an answer named. */
    private val own: Set<String> = buildSet {
        val base = ConnectorRunner(service, entry.address, entry.user, secret, this@ConnectorConnection).base(raw = true)
        base.toHttpUrlOrNull()?.let { add(it.origin) }
        (service.data["hosts"] as? JsonObject)?.values?.forEach { host -> host.text?.toHttpUrlOrNull()?.let { add(it.origin) } }
    }

    private val HttpUrl.origin get() = "$scheme://$host:$port"

    override suspend fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray?): ConnectorReply {
        val target = url.toHttpUrlOrNull() ?: throw ConnectorException(Kind.ADDRESS, "Error: the address of ${service.title} is not valid.")
        // OkHttp tidies addresses up. If that led to another path, the permission was for something else.
        val asked = try { URI(url).rawPath.orEmpty() } catch (_: Exception) { null }
        if (asked != null && asked.ifEmpty { "/" }.split("/").any { it == "." || it == ".." }) throw wrong("this path is not allowed.")
        val mine = target.origin in own
        return http.send(service.title, target, headers, method,
            // Set by hand, so that OkHttp adds no charset to the type.
            body?.toRequestBody(headers["Content-Type"]?.toMediaTypeOrNull()),
            certificate = if (mine) entry.certificate else "",
            // A change that was perhaps already done must not be done twice.
            repeatable = method in setOf("GET", "HEAD", "PROPFIND", "REPORT"), outside = !mine)
    }

    override suspend fun socket(url: String, token: String, message: JsonObject): JsonElement =
        http.socket(service.title, url, token, message, entry.certificate)

    override suspend fun mail(message: JsonObject): JsonElement = MailBox(service.title, entry, zone).run(message)
}
