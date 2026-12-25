package com.newoether.agora.group

import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** The way to the host of a group. A [GroupException] is an answer of the host, an [IOException] means there was none. */
internal interface GroupHost {
    suspend fun ask(ask: JsonObject, waitSeconds: Int = 0): JsonElement
}

internal class GroupLink(
    private val addresses: List<String>,
    private val fingerprint: String,
    private val who: String,
    private val secret: ByteArray,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) : GroupHost {
    private class Session(val id: ByteArray, val keys: GroupKeys, val address: String, val until: Long) { var number = 0L }

    private val mutex = Mutex()
    private var session: Session? = null
    private var good: String? = null

    override suspend fun ask(ask: JsonObject, waitSeconds: Int): JsonElement {
        val question = groupJson.encodeToString(ask).toByteArray()
        for (attempt in 1..2) {
            var number = 0L
            val now = mutex.withLock {
                (session?.takeIf { it.until > now() } ?: hello().also { session = it }).also { number = ++it.number }
            }
            val body = now.id + GroupWire.numberBytes(number) + GroupWire.seal(now.keys.up, GroupWire.UP, number, now.id, question)
            var problem: IOException? = null
            val data = try {
                send(now.address, "/m", body, waitSeconds)
            } catch (gone: IOException) {
                problem = gone
                null
            }
            if (data != null) {
                val answer = groupJson.parseToJsonElement(GroupWire.open(now.keys.down, GroupWire.DOWN, number, now.id, data).decodeToString()).jsonObject
                (answer["error"] as? JsonPrimitive)?.contentOrNull?.let { throw GroupException(it.take(300)) }
                return answer["ok"] ?: throw IOException("no answer")
            }
            // The host was restarted, or the way changed: once more with new keys.
            mutex.withLock { if (session === now) session = null }
            if (attempt == 2) throw problem ?: IOException("the host does not answer")
        }
        throw IOException("the host does not answer")
    }

    private suspend fun hello(): Session {
        var problem: IOException? = null
        for (address in (listOfNotNull(good) + addresses).distinct()) {
            val (body, kept) = GroupWire.hello(who, secret, System.currentTimeMillis() / 1000)
            val data = try {
                send(address, "/h", body, 0)
            } catch (unreachable: IOException) {
                problem = unreachable
                continue
            } ?: throw GroupException(UNKNOWN)
            val (id, keys) = GroupWire.answered(secret, kept, data)
            good = address
            return Session(id, keys, address, now() + SESSION_MS)
        }
        throw problem ?: IOException("no address")
    }

    /** Null if the host does not want to talk to us. */
    private suspend fun send(address: String, path: String, body: ByteArray, waitSeconds: Int): ByteArray? {
        val (host, port) = groupAddress(address) ?: throw IOException("no address")
        val raw = Socket()
        // Blocking reads do not notice a cancelled coroutine. Closing the socket ends them.
        return closing(raw) {
            raw.connect(InetSocketAddress(host, port), CONNECT_MS)
            raw.tcpNoDelay = true
            raw.soTimeout = waitSeconds * 1000 + 15_000
            secure(raw, port).use { socket ->
                socket.outputStream.apply {
                    write("POST $path HTTP/1.0\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray() + body)
                    flush()
                }
                answer(socket.inputStream)
            }
        }
    }

    private suspend fun <T> closing(raw: Socket, block: () -> T): T = suspendCancellableCoroutine { waiting ->
        waiting.invokeOnCancellation { runCatching { raw.close() } }
        io.dispatch(EmptyCoroutineContext) {
            val result = runCatching(block)
            runCatching { raw.close() }
            waiting.resumeWith(result)
        }
    }

    private fun secure(raw: Socket, port: Int): SSLSocket {
        if (!SUPPORTED) throw GroupException("Group chats need Android 10 or newer.")
        val context = SSLContext.getInstance("TLSv1.3").apply { init(null, arrayOf(Pinned(fingerprint)), null) }
        // The name of the host would travel in the clear, and nobody needs it.
        return (context.socketFactory.createSocket(raw, "localhost", port, true) as SSLSocket).apply {
            sslParameters = sslParameters.apply {
                protocols = arrayOf("TLSv1.3")
                serverNames = listOf(SNIHostName("localhost"))
            }
            startHandshake()
        }
    }

    /** Trusts the one certificate whose fingerprint is in the invite. Checked before anything is sent. */
    private class Pinned(private val fingerprint: String) : X509TrustManager {
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException("unexpected client")
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            val seen = sha256((chain.firstOrNull() ?: throw CertificateException("no certificate")).encoded).toHexText()
            if (!MessageDigest.isEqual(seen.toByteArray(), fingerprint.toByteArray())) throw CertificateException("another server answers there")
        }
    }

    internal companion object {
        const val UNKNOWN = "The host does not know this invite or member any more, or the group is closed."
        private const val CONNECT_MS = 6_000
        private const val SESSION_MS = 3_540_000L
        private const val MOST = 4_000_000

        /** TLS 1.3 came with Android 10. */
        val SUPPORTED: Boolean get() = Build.VERSION.SDK_INT == 0 || Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

        /** Reads a short HTTP answer up to its end. Null for anything but 200. */
        fun answer(input: InputStream): ByteArray? {
            val all = ByteArrayOutputStream()
            val part = ByteArray(16_384)
            while (true) {
                val count = input.read(part)
                if (count < 0) break
                all.write(part, 0, count)
                if (all.size() > MOST) throw IOException("the answer is too long")
            }
            val data = all.toByteArray()
            var end = -1
            for (i in 0..minOf(data.size - 4, 16_384)) {
                if (data[i] == CR && data[i + 1] == LF && data[i + 2] == CR && data[i + 3] == LF) { end = i; break }
            }
            if (end < 0) throw IOException("no answer")
            val head = data.copyOf(end).decodeToString().split("\r\n")
            if (head[0].split(' ').getOrNull(1) != "200") return null
            val body = data.copyOfRange(end + 4, data.size)
            val length = head.firstOrNull { it.startsWith("content-length:", ignoreCase = true) }?.substringAfter(':')?.trim()?.toIntOrNull()
            if (length != null && body.size < length) throw IOException("the answer is not complete")
            return body
        }

        private const val CR = '\r'.code.toByte()
        private const val LF = '\n'.code.toByte()
    }
}

/** The answer to an accepted invite. */
@Serializable
internal class Joined(val member: String, val secret: String, val title: String, val state: String, val group: String)

internal fun groupAsk(op: String, fill: JsonObjectBuilder.() -> Unit = {}): JsonObject = buildJsonObject { put("op", op); fill() }
