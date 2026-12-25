package com.newoether.agora.sync.noir

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** The second step, and the way through the browser. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class NoirSignInTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sync = mockk<NoirSyncCoordinator>(relaxed = true)
    private val secrets = mockk<NoirSecrets>(relaxed = true)
    private lateinit var noir: NoirConnection

    @Before fun setUp() {
        context.getSharedPreferences("noir_session", Context.MODE_PRIVATE).edit().clear().commit()
        every { sync.secrets } returns secrets
        every { secrets.state } returns MutableStateFlow(NoirSecretsState())
        noir = NoirConnection(sync, NoirSessionStore(context, seal = { "sealed:$it" }, open = { it.removePrefix("sealed:") }),
            { emptyList() }, scope, MutableStateFlow(false))
    }

    @After fun tearDown() = scope.cancel()

    private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(30_000) { block() } }

    @Test fun onlyTheAnswerToThisSignInCounts() = test {
        val page = noir.startBrowser("https://noir.example.org/mara", null, true).toHttpUrl()
        assertEquals("/mara/login", page.encodedPath)
        assertEquals(43, page.queryParameter("app")!!.length)
        noir.browserReturned("stolen", "guess")
        noir.browserReturned(null, page.queryParameter("state"))
        assertNull(noir.browserAnswer.value)
        val before = page.queryParameter("state")
        val state = noir.startBrowser("https://noir.example.org", null, true).toHttpUrl().queryParameter("state")
        noir.browserReturned("old", before)
        assertNull(noir.browserAnswer.value)
        noir.browserReturned("good", state)
        assertEquals("good", noir.browserAnswer.value!!.code)
    }

    private suspend fun failure(block: suspend () -> Unit): NoirHttpException {
        try {
            block()
        } catch (expected: NoirHttpException) {
            return expected
        }
        fail()
        error("unreachable")
    }

    /** Runs against a real NOIR server when one is given. Its owner has the second step on, with the secret in the file. */
    @Test fun liveServer() = test {
        val port = System.getenv("NOIR_SIGNIN_PORT") ?: return@test
        val folder = File(System.getenv("NOIR_SIGNIN_FOLDER"))
        val certificate = File(folder, "cert.pem").readBytes()
        val first = failure { noir.signIn("https://127.0.0.1:$port", certificate, "owner", "fixture-password", true) }
        assertEquals(listOf("code", "recovery"), first.second!!.ways)
        val wrong = failure { noir.secondStep("000000") }
        assertTrue(wrong.message, wrong.message!!.contains("not right"))
        noir.secondStep(code(File(folder, "secret").readText().trim()))
        assertEquals("owner", noir.account.value!!.username)
        noir.signOut()

        val state = noir.startBrowser("https://127.0.0.1:$port", certificate, true).toHttpUrl()
        val answer = File(folder, "recovery").readText().trim()
        val link = browser(state.queryParameter("app")!!, port, answer, certificate)
        noir.browserReturned(link, state.queryParameter("state"))
        assertNotNull(noir.finishBrowser(noir.browserAnswer.value!!))
        assertEquals("owner", noir.account.value!!.username)
        assertNull(noir.browserAnswer.value)
        println("LIVE second step and browser")
    }

    /** What the page in the browser does. */
    private fun browser(challenge: String, port: String, recovery: String, certificate: ByteArray): String {
        val own = java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(certificate.inputStream())
        val roots = java.security.KeyStore.getInstance("PKCS12").apply { load(null, null); setCertificateEntry("own", own) }
        val trust = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm()).apply { init(roots) }
        val tls = javax.net.ssl.SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }
        fun post(path: String, body: String): String {
            val connection = java.net.URL("https://127.0.0.1:$port/api/$path").openConnection() as javax.net.ssl.HttpsURLConnection
            connection.sslSocketFactory = tls.socketFactory
            connection.setHostnameVerifier { _, _ -> true }
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toByteArray()) }
            return (if (connection.responseCode < 400) connection.inputStream else connection.errorStream).reader().readText()
        }
        fun find(text: String, name: String) = Regex("\"$name\": *\"([^\"]+)\"").find(text)!!.groupValues[1]
        val asked = post("login", """{"username":"owner","password":"fixture-password","app":"$challenge"}""")
        return find(post("login/second", """{"ticket":"${find(asked, "ticket")}","code":"$recovery","app":"$challenge"}"""), "app_code")
    }

    private fun code(secret: String): String {
        val bits = secret.map { "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(it).toString(2).padStart(5, '0') }.joinToString("")
        val key = bits.chunked(8).filter { it.length == 8 }.map { it.toInt(2).toByte() }.toByteArray()
        val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(key, "HmacSHA1")) }
            .doFinal(ByteBuffer.allocate(8).putLong(System.currentTimeMillis() / 30_000).array())
        val at = mac.last().toInt() and 15
        return "%06d".format((ByteBuffer.wrap(mac, at, 4).int and 0x7fffffff) % 1_000_000)
    }
}
