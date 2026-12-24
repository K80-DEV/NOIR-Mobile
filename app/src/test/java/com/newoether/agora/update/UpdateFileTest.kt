package com.newoether.agora.update

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.util.UpdateApk
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class UpdateFileTest {
    private val bytes = ByteArray(200_000) { it.toByte() }
    private val sum = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private var asked = 0
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        createContext("/") { exchange ->
            asked++
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            runCatching { exchange.responseBody.use { it.write(bytes) } }
        }
        start()
    }
    private val url = "http://127.0.0.1:${server.address.port}/noir.apk"
    private val update = UpdateFile(ApplicationProvider.getApplicationContext<Context>(), OkHttpClient())

    @After fun tearDown() = server.stop(0)

    @Test
    fun aCompleteFileIsKeptAndNotLoadedAgain() = runBlocking {
        var last = 0f
        update.fetch(UpdateApk(url, bytes.size.toLong(), sum)) { last = it }
        assertArrayEquals(bytes, update.file.readBytes())
        assertEquals(1f, last)
        update.fetch(UpdateApk(url, bytes.size.toLong(), sum)) { }
        assertEquals(1, asked)
        assertFalse(update.isNewerNoir())
    }

    @Test
    fun aWrongFileIsNotKept() = runBlocking {
        for (apk in listOf(
            UpdateApk(url, bytes.size.toLong(), "0".repeat(64)), UpdateApk(url, 10, null), UpdateApk(url, bytes.size + 1L, null),
        )) {
            try { update.fetch(apk) { }; fail("accepted $apk") } catch (expected: IOException) { }
            assertEquals(emptyList<String>(), update.file.parentFile!!.list()!!.toList())
        }
    }

    @Test
    fun theKeyMustBeTheSame() {
        assertTrue(UpdateFile.sameKey(setOf("a"), setOf("a")))
        assertTrue(UpdateFile.sameKey(setOf("a"), setOf("a", "newer")))
        assertFalse(UpdateFile.sameKey(setOf("a"), setOf("b")))
        assertFalse(UpdateFile.sameKey(emptySet(), setOf("b")))
    }
}
