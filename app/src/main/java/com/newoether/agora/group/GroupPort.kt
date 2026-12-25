package com.newoether.agora.group

import com.newoether.agora.util.DebugLog
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.math.BigInteger
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.spec.ECGenParameterSpec
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder

/**
 * The port of the groups on this phone. It is open only while a group is open, tells strangers
 * nothing about itself, and answers from the internet only for a group that allows it.
 */
internal class GroupPort(private val home: GroupHome, private val now: () -> Long) {
    private var socket: ServerSocket? = null
    private var guard: ScheduledExecutorService? = null
    private val places = mutableMapOf<InetAddress, Int>()
    private val workers = Semaphore(MOST_WORKERS)
    private val limiter = GroupLimiter(now)

    val isOpen @Synchronized get() = socket?.isClosed == false

    /** Throws an [IOException] if the port cannot be opened. */
    @Synchronized
    fun open(port: HostPort) {
        if (isOpen) return
        val context = context(port)
        val server = ServerSocket()
        try {
            server.reuseAddress = true
            server.bind(InetSocketAddress(port.port), 50)
        } catch (used: IOException) {
            server.close()
            throw used
        }
        val watch = Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "group-guard").apply { isDaemon = true } }
        socket = server
        guard = watch
        thread(name = "group-port", isDaemon = true) {
            while (!server.isClosed) {
                val guest = try { server.accept() } catch (_: IOException) { if (server.isClosed) break else { Thread.sleep(200); continue } }
                take(guest, context, watch)
            }
        }
    }

    @Synchronized
    fun close() {
        socket?.close()
        guard?.shutdownNow()
        socket = null
        guard = null
    }

    private fun take(guest: Socket, context: SSLContext, watch: ScheduledExecutorService) {
        val ip = guest.inetAddress
        val near = isNear(ip)
        val room = synchronized(places) {
            val free = places.getOrDefault(ip, 0) < MOST_PER_ADDRESS && (near || home.anyInternet) && workers.tryAcquire()
            if (free) places[ip] = places.getOrDefault(ip, 0) + 1
            free
        }
        if (!room) return shut(guest)
        thread(name = "group-guest", isDaemon = true) {
            try {
                work(guest, context, watch, ip, near)
            } catch (error: Exception) {
                DebugLog.d("GroupPort", "refused: ${error.javaClass.simpleName}")
            } finally {
                shut(guest)
                synchronized(places) { places[ip]?.let { if (it > 1) places[ip] = it - 1 else places.remove(ip) } }
                workers.release()
            }
        }
    }

    private fun shut(socket: Socket) { runCatching { socket.close() } }

    private fun work(guest: Socket, context: SSLContext, watch: ScheduledExecutorService, ip: InetAddress, near: Boolean) {
        guest.soTimeout = ARRIVE_MS
        // A handshake or a request that drips in does not hold a place.
        val limit = watch.schedule({ shut(guest) }, ARRIVE_MS.toLong(), TimeUnit.MILLISECONDS)
        val tls = context.socketFactory.createSocket(guest, "localhost", guest.port, true) as SSLSocket
        tls.useClientMode = false
        tls.enabledProtocols = arrayOf("TLSv1.3")
        tls.startHandshake()
        val request = read(tls.inputStream)
        limit.cancel(false)
        val answer = request?.takeIf { limiter.allow("ask|$ip", 600, 600) }?.let { (path, body) ->
            runCatching {
                when (path) {
                    "/h" -> if (limiter.allow("hello|$ip", 30, 60)) home.welcome(body, near) else null
                    "/m" -> runBlocking { home.receive(body, near) }
                    else -> null
                }
            }.onFailure { DebugLog.d("GroupPort", "refused: ${it.javaClass.simpleName}") }.getOrNull()
        }
        tls.outputStream.apply {
            write("HTTP/1.0 ${if (answer == null) "404 Not Found" else "200 OK"}\r\nContent-Length: ${answer?.size ?: 0}\r\n\r\n".toByteArray() + (answer ?: ByteArray(0)))
            flush()
        }
        tls.close()
    }

    internal companion object {
        private const val ARRIVE_MS = 15_000
        private const val MOST_WORKERS = 64
        private const val MOST_PER_ADDRESS = 32
        private const val MOST_BODY = 200_000

        /** Path and body of a POST, or null for anything else. */
        fun read(input: InputStream): Pair<String, ByteArray>? {
            val head = ByteArrayOutputStream()
            var last = 0
            while (last != END) {
                val next = input.read()
                if (next < 0 || head.size() > 4_000) return null
                head.write(next)
                last = (last shl 8) or next
            }
            val lines = head.toByteArray().decodeToString().split("\r\n")
            val (method, path) = lines[0].split(' ').takeIf { it.size >= 2 } ?: return null
            val size = lines.firstOrNull { it.startsWith("content-length:", ignoreCase = true) }?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
            if (method != "POST" || size !in 1..MOST_BODY) return null
            val body = ByteArray(size)
            var at = 0
            while (at < size) at += input.read(body, at, size - at).also { if (it < 0) return null }
            return path to body
        }

        private const val END = 0x0d0a0d0a

        /** The own network, a VPN with private addresses, or Tailscale and the like. */
        fun isNear(address: InetAddress): Boolean {
            val bytes = address.address
            if (address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress) return true
            return bytes.size == 4 && bytes[0].toInt() and 0xff == 100 && bytes[1].toInt() and 0xc0 == 64 ||
                bytes.size == 16 && bytes[0].toInt() and 0xfe == 0xfc
        }

        /** Number, certificate and key of the port. Made once, so that invites and members stay valid. */
        fun make(): HostPort {
            val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), groupRandom) }.generateKeyPair()
            val name = X500Name("CN=localhost")      // tells strangers nothing
            val time = System.currentTimeMillis()
            val certificate = JcaX509CertificateConverter().getCertificate(
                JcaX509v3CertificateBuilder(name, BigInteger(120, groupRandom).add(BigInteger.ONE), Date(time - 2 * DAY), Date(time + 7_300 * DAY), name, pair.public)
                    .build(JcaContentSignerBuilder("SHA256withECDSA").build(pair.private)),
            )
            val password = randomBytes(24).toHexText()
            val keys = ByteArrayOutputStream()
            KeyStore.getInstance("PKCS12").apply {
                load(null, null)
                setKeyEntry("group", pair.private, password.toCharArray(), arrayOf(certificate))
                store(keys, password.toCharArray())
            }
            return HostPort(freePort(), emptyList(), keys.toByteArray().toBase64(), password, sha256(certificate.encoded).toHexText())
        }

        /** An obscure one that no other app uses right now. */
        fun freePort(): Int {
            repeat(50) {
                val port = 20_000 + groupRandom.nextInt(40_000)
                if (runCatching { ServerSocket(port).close() }.isSuccess) return port
            }
            throw IOException("no free port")
        }

        private fun context(port: HostPort): SSLContext {
            val store = KeyStore.getInstance("PKCS12").apply { load(ByteArrayInputStream(port.keys.fromBase64()), port.password.toCharArray()) }
            val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, port.password.toCharArray()) }
            return SSLContext.getInstance("TLSv1.3").apply { init(keys.keyManagers, null, null) }
        }

        private const val DAY = 86_400_000L
    }
}
