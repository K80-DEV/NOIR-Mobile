package com.newoether.agora.data.cloud

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.data.BackupEntry
import com.newoether.agora.sync.noir.NoirCertificate
import com.newoether.agora.util.SecretCrypto
import com.sun.net.httpserver.HttpServer
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Credentials
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Nextcloud is a stand-in with the answers of version 35. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CloudBackupTest {
    private val files: MutableMap<String, ByteArray> = ConcurrentHashMap<String, ByteArray>().apply { listOf("files", "uploads").forEach { put("/cloud/remote.php/dav/$it/noir id", FOLDER) } }
    private val asked = CopyOnWriteArrayList<String>()
    @Volatile private var trouble: (String, String) -> Int? = { _, _ -> null }
    @Volatile private var agreed = false
    @Volatile private var revoked = false
    @Volatile private var moved = 201
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = java.util.concurrent.Executors.newCachedThreadPool()
        createContext("/") { exchange ->
            val body = exchange.requestBody.readBytes()
            val method = exchange.requestMethod
            val path = exchange.requestURI.path.trimEnd('/')
            asked += "$method $path"
            val (status, answer) = trouble(method, path)?.let { it to "" }
                ?: answer(method, path, body, exchange.requestHeaders.mapValues { it.value.first() })
            exchange.sendResponseHeaders(status, if (answer.isEmpty()) -1 else answer.toByteArray().size.toLong())
            exchange.responseBody.use { it.write(answer.toByteArray()) }
        }
        start()
    }
    private val address = "http://127.0.0.1:${server.address.port}/cloud"
    private val scope = CoroutineScope(Dispatchers.Default)
    private val stored = CloudBackup.preferences(ApplicationProvider.getApplicationContext())
    private var newest: Pair<String, ByteArray>? = null
    private val planned = CopyOnWriteArrayList<Boolean>()

    private fun answer(method: String, path: String, body: ByteArray, headers: Map<String, String>): Pair<Int, String> {
        if (path == "/cloud/index.php/login/v2") {
            return 200 to """{"poll":{"token":"tok","endpoint":"http://192.0.2.1/steal"},"login":"https://cloud.example/flow/1"}"""
        }
        if (path == "/cloud/index.php/login/v2/poll") {
            return if (agreed && body.decodeToString() == "token=tok") 200 to """{"server":"http://192.0.2.1","loginName":"$LOGIN","appPassword":"$PASSWORD"}""" else 404 to "[]"
        }
        if (headers["Authorization"] != Credentials.basic(LOGIN, PASSWORD) || revoked) return 401 to ""
        if (path == "/cloud/ocs/v2.php/cloud/user") return 200 to """{"ocs":{"data":{"id":"noir id"}}}"""
        if (path == "/cloud/ocs/v2.php/core/apppassword") return (200 to "").also { revoked = true }
        val parent = path.substringBeforeLast('/')
        return when (method) {
            "MKCOL" -> when {
                path in files -> 405 to ""
                parent !in files -> 409 to ""
                else -> (201 to "").also { files[path] = FOLDER }
            }
            "PROPFIND" -> if (path !in files) 404 to "" else 207 to files.keys.filter { it == path || it.substringBeforeLast('/') == path }.joinToString(
                "", """<?xml version="1.0"?><d:multistatus xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns">""", "</d:multistatus>",
            ) { name ->
                val href = name.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
                val size = files.getValue(name).takeIf { it !== FOLDER }?.let { "<d:getcontentlength>${it.size}</d:getcontentlength>" }.orEmpty()
                "<d:response><d:href>$href</d:href><d:propstat><d:prop><d:resourcetype/>$size</d:prop></d:propstat></d:response>"
            }
            "PUT" -> (201 to "").also { files[path] = body }
            "DELETE" -> (if (files.remove(path) != null) 204 else 404) to ""
            "MOVE" -> {
                val parts = files.keys.filter { it.startsWith("$parent/") }.sorted()
                val whole = parts.fold(ByteArray(0)) { all, part -> all + files.getValue(part) }
                if (whole.size.toString() != headers["Oc-total-length"]) return 400 to ""
                files[URI(headers.getValue("Destination")).path] = whole
                (parts + parent).forEach(files::remove)
                moved to ""
            }
            else -> 405 to ""
        }
    }

    private fun cloud(certificate: NoirCertificate = NoirCertificate("", byteArrayOf(1), trusted = true)) = CloudBackup(
        stored, scope,
        newest = { newest?.let { BackupEntry(it.first, 1, Uri.EMPTY, null) } },
        open = { newest!!.second.inputStream() },
        schedule = { planned += it },
        connection = { url, pinned -> Nextcloud(url, pinned, OkHttpClient(), part = 1000, pauseMs = 5) },
        certificateOf = { certificate }, pauseMs = 10,
    )

    private fun wait(cloud: CloudBackup, until: (CloudState) -> Boolean) = runBlocking { withTimeout(10_000) { cloud.state.first(until) } }

    private fun connected(): CloudBackup = cloud().also { cloud ->
        agreed = true
        cloud.connect(address)
        wait(cloud) { it.connected }
    }

    private fun backup(day: Int, size: Int = 3500): String =
        "NOIR_backup_2026-12-%02d_03-30-00.agora".format(day).also { newest = it to ("NOIRENC1".toByteArray() + ByteArray(size) { i -> (i * day).toByte() }) }

    private fun there(cloud: CloudBackup): Map<String, ByteArray> {
        val root = "/cloud/remote.php/dav/files/noir id/${cloud.state.value.folder}/"
        return files.filterKeys { it.startsWith(root) }.mapKeys { it.key.removePrefix(root) }
    }

    @Before fun fakeKeystore() {
        stored.edit().clear().commit()
        mockkObject(SecretCrypto)
        every { SecretCrypto.encrypt(any()) } answers { "enc:v1:" + firstArg<String>().reversed() }
        every { SecretCrypto.decrypt(any()) } answers { firstArg<String>().removePrefix("enc:v1:").reversed() }
    }

    @After fun close() {
        unmockkObject(SecretCrypto)
        scope.cancel()
        server.stop(0)
    }

    @Test fun addressesFromTheBrowserAreFine() {
        val fine = "https://cloud.example.org/"
        for (typed in listOf("cloud.example.org", " https://cloud.example.org/ ", "https://cloud.example.org/index.php/apps/files/?dir=/x#y", "https://cloud.example.org/apps/dashboard/")) {
            assertEquals(typed, fine, Nextcloud.addressOf(typed).toString())
        }
        assertEquals("https://example.org/my%20cloud", Nextcloud.addressOf("https://example.org/my cloud/login").toString())
        for (typed in listOf("", "ftp://x", "https://me:secret@cloud.example.org")) {
            assertThrows(typed, CloudException::class.java) { Nextcloud.addressOf(typed) }
        }
        val open = assertThrows(CloudException::class.java) { Nextcloud(Nextcloud.addressOf("http://cloud.example.org")) }
        assertEquals("no login over open http on the internet", CloudProblem.ADDRESS, open.problem)
        assertEquals("Pixel 10 Pro 00ff", CloudBackup.folderName("Pixel 10/../Pro", 255))
        assertEquals("Phone 0001", CloudBackup.folderName("..", 1))
    }

    @Test fun theBrowserSignsInAndNextcloudCannotNameAnotherPlace() {
        val cloud = cloud()
        cloud.connect("$address/index.php/apps/files/")
        assertEquals("https://cloud.example/flow/1", wait(cloud) { it.page != null }.page)
        assertFalse(cloud.state.value.connected)
        agreed = true
        val state = wait(cloud) { it.connected && !it.busy }
        assertEquals(address, state.address)
        assertTrue(state.folder, state.folder.startsWith("NOIR/"))
        assertNull(state.page)
        assertEquals(listOf(true), planned)
        assertFalse("the password is not readable", PASSWORD in stored.all.toString())
        assertEquals("after a restart", state, cloud().state.value)
    }

    @Test fun anUnknownCertificateIsAskedAboutFirst() {
        val cloud = cloud(NoirCertificate("https://127.0.0.1/", byteArrayOf(5), trusted = false))
        cloud.connect("https://127.0.0.1:${server.address.port}/cloud")
        assertArrayEquals(byteArrayOf(5), wait(cloud) { it.certificate != null && !it.busy }.certificate!!.encoded)
        assertEquals(emptyList<String>(), asked)
        cloud.cancelConnecting()
        assertNull(cloud.state.value.certificate)
    }

    @Test fun theNewestBackupArrivesUnchangedAndOldOnesGo() = runBlocking {
        val cloud = connected()
        val root = "/cloud/remote.php/dav/files/noir id/${cloud.state.value.folder}/"
        files[root + "photo.jpg"] = byteArrayOf(1)
        cloud.change(keep = 3)
        val names = (1..5).map { day ->
            backup(day).also { assertNull(cloud.sendNewest()) }
        }
        assertEquals((names.takeLast(3) + "photo.jpg").toSet(), there(cloud).keys)
        assertArrayEquals(newest!!.second, there(cloud).getValue(names.last()))
        assertTrue(asked.any { it.startsWith("PUT") && it.endsWith("/00004") })
        asked.clear()
        assertNull(cloud.sendNewest())
        assertEquals("nothing to do", emptyList<String>(), asked)
        backup(6, size = 10)
        assertNull("a small one goes in one piece", cloud.sendNewest())
        assertArrayEquals(newest!!.second, there(cloud).getValue(newest!!.first))
    }

    /** The way everybody gets there: backups, then encryption, then Nextcloud. */
    @Test fun anOpenBackupIsReplacedByAnEncryptedOne() = runBlocking {
        val cloud = connected()
        newest = "NOIR_backup_2026-12-01_03-30-00.agora" to "PK".toByteArray() + ByteArray(3000)
        var made = 0
        assertEquals("still without encryption", CloudProblem.NOT_ENCRYPTED, cloud.sendEncrypted({ false }) { made++; true })
        assertEquals("no new one", CloudProblem.NOT_ENCRYPTED, cloud.sendEncrypted({ true }) { false })
        assertEquals(0, made)
        assertEquals(emptySet<String>(), there(cloud).keys)
        assertNull(cloud.sendEncrypted({ true }) { made++; backup(2); true })
        assertEquals(1, made)
        assertEquals(setOf(newest!!.first), there(cloud).keys)
        assertNull(cloud.state.value.problem)
        assertNull(cloud.sendEncrypted({ true }) { made++; true })
        assertEquals("only once", 1, made)
    }

    @Test fun goesOnWithTheMissingParts() = runBlocking {
        val cloud = connected()
        val name = backup(1)
        trouble = { _, path -> 503.takeIf { path.endsWith("/00003") } }
        assertEquals(CloudProblem.UNREACHABLE, cloud.sendNewest())
        assertEquals("no half file", emptySet<String>(), there(cloud).keys)
        trouble = { _, _ -> null }
        asked.clear()
        moved = 504                                // a proxy that does not wait
        assertNull(cloud.sendNewest())
        assertEquals(listOf("00003", "00004"), asked.filter { it.startsWith("PUT") }.map { it.takeLast(5) })
        assertArrayEquals(newest!!.second, there(cloud).getValue(name))
        assertNull(cloud.state.value.problem)
    }

    @Test fun onlyEncryptedBackupsLeaveThePhone() = runBlocking {
        val cloud = connected()
        assertNull("no backup yet", cloud.sendNewest())
        asked.clear()
        backup(1)
        newest = newest!!.first to "PK open archive".toByteArray()
        assertEquals(CloudProblem.NOT_ENCRYPTED, cloud.sendNewest())
        newest = newest!!.first to ByteArray(0)
        assertEquals(CloudProblem.NOT_ENCRYPTED, cloud.sendNewest())
        assertEquals(emptyList<String>(), asked)
    }

    @Test fun problemsAreSaidAndDeleteNothing() = runBlocking {
        val cloud = connected()
        cloud.change(keep = 1)
        val first = backup(1)
        assertNull(cloud.sendNewest())
        backup(2)
        for ((status, problem) in listOf(507 to CloudProblem.SPACE, 401 to CloudProblem.LOGIN, 503 to CloudProblem.UNREACHABLE, 403 to CloudProblem.OTHER)) {
            trouble = { method, _ -> status.takeIf { method == "PUT" } }
            assertEquals(problem, cloud.sendNewest())
            assertEquals(setOf(first), there(cloud).keys)
        }
        assertEquals(403, cloud.state.value.problemStatus)
    }

    @Test fun disconnectingDeletesTheLoginButNoBackup() = runBlocking {
        val cloud = connected()
        val name = backup(1)
        cloud.sendNewest()
        val folder = there(cloud)
        assertTrue(cloud.disconnect())
        assertTrue(revoked)
        assertTrue(stored.all.isEmpty())
        assertFalse(cloud.state.value.connected)
        assertEquals(setOf(name), folder.keys)
        assertTrue(files.keys.any { it.endsWith(name) })
        assertNull(cloud.sendNewest())
    }

    private companion object {
        const val LOGIN = "noir@example.org"
        const val PASSWORD = "made-up-app-password"
        val FOLDER = ByteArray(0)
    }
}
