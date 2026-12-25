package com.newoether.agora.data.cloud

import android.util.Xml
import com.newoether.agora.api.HttpClient
import com.newoether.agora.sync.noir.NoirSyncApi
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Credentials
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import org.xmlpull.v1.XmlPullParser

internal enum class CloudProblem { ADDRESS, NO_NEXTCLOUD, LOGIN, SPACE, UNREACHABLE, NOT_ENCRYPTED, OTHER }

internal class CloudException(val problem: CloudProblem, val status: Int = 0, detail: String = "") :
    IOException(detail.ifEmpty { "$problem $status" })

internal data class CloudLogin(val name: String, val password: String)

/**
 * The user's own Nextcloud: sign-in in the browser, and files that go there in parts.
 *
 * Redirects are not followed, because every request carries the login. [certificate] is one that the user
 * confirmed by hand (Base64), or empty.
 */
internal class Nextcloud(
    val address: HttpUrl,
    certificate: String = "",
    client: OkHttpClient = HttpClient.client,
    private val part: Long = 16L * 1024 * 1024,
    private val pauseMs: Long = 10_000,
) {
    private val http: OkHttpClient

    init {
        try {
            HttpClient.guardCleartextCredentials(address.toString(), mapOf("Authorization" to "x"))
        } catch (_: IOException) {
            throw CloudException(CloudProblem.ADDRESS)
        }
        val plain = client.newBuilder().followRedirects(false).followSslRedirects(false)
            .callTimeout(0, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS)
            // Nextcloud answers only after it has put a large file together.
            .readTimeout(30, TimeUnit.MINUTES).build()
        http = try {
            if (certificate.isEmpty() || !address.isHttps) plain
            else NoirSyncApi.pinned(plain, address.host, Base64.getDecoder().decode(certificate))
        } catch (failure: GeneralSecurityException) {
            throw CloudException(CloudProblem.UNREACHABLE, detail = failure.message.orEmpty())
        }
    }

    // --- sign-in ---

    /** The page where the user agrees, and the token to ask with. */
    suspend fun signIn(): Pair<HttpUrl, String> {
        val reply = send("POST", at("index.php", "login", "v2"), ByteArray(0).toRequestBody())
        val found = reply.json()
        val page = (found["login"] as? JsonPrimitive)?.content?.toHttpUrlOrNull()
        val token = ((found["poll"] as? JsonObject)?.get("token") as? JsonPrimitive)?.content
        if (reply.status != 200 || page == null || token == null) throw CloudException(CloudProblem.NO_NEXTCLOUD, reply.status)
        return page to token
    }

    /** Null while the user has not agreed. The answer names an address to ask, but only [address] is used. */
    suspend fun signedIn(token: String): CloudLogin? {
        val reply = send("POST", at("index.php", "login", "v2", "poll"), FormBody.Builder().add("token", token).build())
        if (reply.status == 404) return null
        val found = reply.json()
        val name = (found["loginName"] as? JsonPrimitive)?.content
        val password = (found["appPassword"] as? JsonPrimitive)?.content
        if (reply.status != 200 || name == null || password == null) throw CloudException(CloudProblem.OTHER, reply.status)
        return CloudLogin(name, password)
    }

    /** The user's ID, which is part of all paths and can differ from the name for the login. */
    suspend fun userId(login: CloudLogin): String {
        val url = at("ocs", "v2.php", "cloud", "user").newBuilder().addQueryParameter("format", "json").build()
        val reply = send("GET", url, null, login, mapOf(OCS)).orFail(200)
        val data = (reply.json()["ocs"] as? JsonObject)?.get("data") as? JsonObject
        return (data?.get("id") as? JsonPrimitive)?.content?.ifEmpty { null } ?: throw CloudException(CloudProblem.NO_NEXTCLOUD)
    }

    /** Deletes the app password in Nextcloud. */
    suspend fun forget(login: CloudLogin) {
        send("DELETE", at("ocs", "v2.php", "core", "apppassword"), null, login, mapOf(OCS)).orFail(200)
    }

    // --- files ---

    inner class Files(private val login: CloudLogin, private val user: String) {
        private fun file(vararg path: String) = at("remote.php", "dav", "files", user, *path)

        private suspend fun ask(method: String, url: HttpUrl, vararg fine: Int, body: RequestBody? = null, headers: Map<String, String> = emptyMap()) =
            send(method, url, body, login, headers).orFail(*fine)

        private suspend fun look(url: HttpUrl, depth: Int): List<CloudFile> =
            readFiles(ask("PROPFIND", url, 207, body = PROPERTIES.toRequestBody(XML), headers = mapOf("Depth" to "$depth")).body)

        /** Makes [folder] with everything above it. */
        suspend fun make(folder: String) {
            val parts = folder.split('/')
            // 405: it is there already
            for (n in 1..parts.size) ask("MKCOL", file(*parts.take(n).toTypedArray()), 201, 405)
        }

        /** Names and sizes. */
        suspend fun list(folder: String): Map<String, Long> =
            look(file(*folder.split('/').toTypedArray()), 1).mapNotNull { f -> f.size?.let { f.name to it } }.toMap()

        suspend fun delete(folder: String, name: String) {
            ask("DELETE", file(*folder.split('/').toTypedArray(), name), 204, 404)
        }

        /**
         * Sends [size] bytes as [name]. When it breaks off, the next call goes on with the parts that are
         * missing: the same file always gets the same place there.
         */
        suspend fun send(folder: String, name: String, size: Long, open: () -> InputStream, told: (Long) -> Unit = {}) {
            make(folder)
            if (list(folder)[name] == size) return
            val target = file(*folder.split('/').toTypedArray(), name)
            if (size <= part) open().use { ask("PUT", target, 201, 204, body = Part(it, size)) }
            else sendParts(target, folder, name, size, open, told)
            if (list(folder)[name] != size) throw CloudException(CloudProblem.OTHER, detail = "The copy does not have the right size")
            told(size)
        }

        private suspend fun sendParts(
            target: HttpUrl, folder: String, name: String, size: Long, open: () -> InputStream, told: (Long) -> Unit,
        ) {
            val step = maxOf(part, (size + MOST_PARTS - 1) / MOST_PARTS)
            val id = MessageDigest.getInstance("SHA-256").digest("$name $size".toByteArray()).take(16).joinToString("") { "%02x".format(it) }
            fun place(vararg path: String) = at("remote.php", "dav", "uploads", user, "noir-$id", *path)
            val headers = mapOf("Destination" to target.toString(), "OC-Total-Length" to "$size")
            val there = if (ask("MKCOL", place(), 201, 405, headers = headers).status == 405) {
                look(place(), 1).associate { it.name to it.size }
            } else {
                emptyMap()
            }
            withContext(Dispatchers.IO) { open() }.use { source ->
                var at = 0L
                var number = 1
                while (at < size) {
                    val length = minOf(step, size - at)
                    val piece = "%05d".format(java.util.Locale.ROOT, number)
                    if (there[piece] == length) withContext(Dispatchers.IO) { source.skipAll(length) }
                    else ask("PUT", place(piece), 201, 204, body = Part(source, length), headers = headers)
                    at += length
                    number++
                    told(at)
                }
            }
            try {
                ask("MOVE", place(".file"), 201, 204, headers = headers)
            } catch (failure: CloudException) {
                // A proxy may stop waiting while Nextcloud still puts the file together.
                if (failure.status !in setOf(502, 504, 524)) throw failure
                repeat(60) {
                    if (list(folder)[name] == size) return
                    delay(pauseMs)
                }
                throw failure
            }
        }
    }

    // --- requests ---

    private class Reply(val status: Int, val body: ByteArray) {
        fun json(): JsonObject = try {
            Json.parseToJsonElement(body.decodeToString()) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        } ?: JsonObject(emptyMap<String, JsonElement>())

        fun orFail(vararg fine: Int): Reply {
            if (status in fine) return this
            throw CloudException(
                when (status) {
                    401 -> CloudProblem.LOGIN
                    507 -> CloudProblem.SPACE
                    502, 503, 504, 524 -> CloudProblem.UNREACHABLE
                    else -> CloudProblem.OTHER
                },
                status,
            )
        }
    }

    private fun at(vararg path: String): HttpUrl =
        address.newBuilder().apply { path.forEach { addPathSegment(it) } }.build()

    private suspend fun send(
        method: String, url: HttpUrl, body: RequestBody?, login: CloudLogin? = null, headers: Map<String, String> = emptyMap(),
    ): Reply {
        val request = Request.Builder().url(url).header("User-Agent", AGENT).method(method, body)
        headers.forEach { (name, value) -> request.header(name, value) }
        login?.let { request.header("Authorization", Credentials.basic(it.name, it.password, Charsets.UTF_8)) }
        return try {
            http.newCall(request.build()).read()
        } catch (known: CloudException) {
            throw known
        } catch (failure: IOException) {
            throw CloudException(CloudProblem.UNREACHABLE, detail = failure.javaClass.simpleName)
        }
    }

    private suspend fun Call.read(): Reply = suspendCancellableCoroutine { waiting ->
        waiting.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (waiting.isActive) waiting.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        val source = it.body.source()
                        if (source.request(MOST_ANSWER + 1)) throw CloudException(CloudProblem.OTHER, detail = "The answer is too long")
                        Reply(it.code, source.readByteArray())
                    }
                }
                if (waiting.isActive) result.fold(waiting::resume, waiting::resumeWithException)
            }
        })
    }

    /** The next [length] bytes of [source]. Never held in memory as a whole, and never sent twice. */
    private class Part(private val source: InputStream, private val length: Long) : RequestBody() {
        override fun contentType(): MediaType = BYTES
        override fun contentLength() = length
        override fun isOneShot() = true
        override fun writeTo(sink: BufferedSink) {
            val buffer = ByteArray(65536)
            var left = length
            while (left > 0) {
                val read = source.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                if (read < 0) throw EOFException("The backup changed while it was sent")
                sink.write(buffer, 0, read)
                left -= read
            }
        }
    }

    companion object {
        /** The name of the app password in Nextcloud. */
        private const val AGENT = "NOIR backups (Android)"
        private const val MOST_PARTS = 9000L         // Nextcloud takes up to 10000
        private const val MOST_ANSWER = 8L * 1024 * 1024
        private val OCS = "OCS-APIRequest" to "true"
        private val BYTES = "application/octet-stream".toMediaType()
        private val XML = "application/xml".toMediaType()
        private const val PROPERTIES =
            """<?xml version="1.0"?><d:propfind xmlns:d="DAV:"><d:prop><d:getcontentlength/><d:resourcetype/></d:prop></d:propfind>"""
        private val PAGES = setOf("index.php", "apps", "login", "remote.php", "settings", "f", "s")

        /** What the user typed or copied from the browser, as the address of the Nextcloud itself. */
        fun addressOf(typed: String): HttpUrl {
            val text = typed.trim()
            val url = (if ("://" in text) text else "https://$text").toHttpUrlOrNull()
            if (url == null || url.username.isNotEmpty() || url.password.isNotEmpty()) throw CloudException(CloudProblem.ADDRESS)
            val clean = url.newBuilder().query(null).fragment(null).encodedPath("/")
            url.pathSegments.takeWhile { it !in PAGES }.filter { it.isNotEmpty() }.forEach { clean.addPathSegment(it) }
            return clean.build()
        }

        internal data class CloudFile(val name: String, val size: Long?)

        private fun readFiles(xml: ByteArray): List<CloudFile> {
            val found = mutableListOf<CloudFile>()
            try {
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
                parser.setInput(xml.inputStream(), null)
                var name = ""
                var size: Long? = null
                while (parser.next() != XmlPullParser.END_DOCUMENT) {
                    if (parser.namespace != "DAV:") continue
                    if (parser.eventType == XmlPullParser.START_TAG) when (parser.name) {
                        "response" -> { name = ""; size = null }
                        "href" -> name = java.net.URLDecoder.decode(parser.nextText().trimEnd('/').substringAfterLast('/').replace("+", "%2B"), "UTF-8")
                        "getcontentlength" -> size = parser.nextText().toLongOrNull()
                    } else if (parser.eventType == XmlPullParser.END_TAG && parser.name == "response") {
                        found += CloudFile(name, size)
                    }
                }
            } catch (failure: org.xmlpull.v1.XmlPullParserException) {
                throw CloudException(CloudProblem.OTHER, detail = failure.javaClass.simpleName)
            } catch (failure: IllegalArgumentException) {
                throw CloudException(CloudProblem.OTHER, detail = failure.javaClass.simpleName)
            }
            return found
        }

        private fun InputStream.skipAll(count: Long) {
            var left = count
            while (left > 0) {
                val skipped = skip(left)
                if (skipped > 0) left -= skipped
                else if (read() >= 0) left--
                else throw EOFException("The backup changed while it was sent")
            }
        }
    }
}
