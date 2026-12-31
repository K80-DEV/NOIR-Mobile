package com.newoether.agora.api

import com.newoether.agora.util.CloudDebugLog as DebugLog
import com.sun.net.httpserver.HttpServer
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

class FirstAnswerTest {
    private var now = 0L
    private val times = FirstAnswer { now }
    private val service = "https://llm.example.com/v1/chat/completions"

    @Before
    fun quiet() {
        mockkObject(DebugLog)
        every { DebugLog.d(any(), any()) } just Runs
        every { DebugLog.e(any(), any()) } just Runs
        every { DebugLog.w(any(), any()) } just Runs
    }

    @After
    fun loud() = unmockkObject(DebugLog)

    private fun heard(url: String, model: String, vararg seconds: Int) = seconds.forEach {
        val wait = times.wait(url, model, first = true)
        now += it * 1_000_000_000L
        wait.answered()
    }

    private fun limit(url: String = service, model: String = "m", bytes: Long = 0, first: Boolean = true) =
        times.wait(url, model, first).limitMillis(bytes)

    @Test
    fun `the limit follows what the model usually needs`() {
        heard(service, "m", 2, 3)
        assertNull("too little is known", limit())
        heard(service, "m", 2)
        assertEquals(30_000L, limit())
        assertEquals("a long chat or a picture gets more time", 130_000L, limit(bytes = 2_000_000))
        assertNull("nobody knows how much is sent", limit(bytes = -1))
        heard(service, "m", 10)
        assertEquals(60_000L, limit())
        assertNull("another model", limit(model = "other"))
        assertNull("another service", limit(url = "https://other.example.com/v1"))
    }

    @Test
    fun `slow models, second tries and the own network have no limit`() {
        heard(service, "m", 50, 50, 50)
        assertNull(limit())
        heard(service, "fast", 1, 1, 1)
        assertNull(limit(model = "fast", first = false))
        heard("http://192.168.1.5:8000/v1", "m", 1, 1, 1)
        assertNull(limit(url = "http://192.168.1.5:8000/v1"))
    }

    @Test
    fun `a request that got lost ends at the limit and a pause later on does not`() {
        val release = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
        server.createContext("/lost") { release.await() }
        server.createContext("/headers") {
            it.sendResponseHeaders(200, 0)
            it.responseBody.flush()
            release.await()
        }
        server.createContext("/closed") { it.close() }
        server.createContext("/thinks") {
            it.sendResponseHeaders(200, 0)
            it.responseBody.apply { write("one\n".toByteArray()); flush() }
            Thread.sleep(1_500)
            it.responseBody.apply { write("two\n".toByteArray()); close() }
        }
        server.start()
        fun lines(path: String, count: Int): List<String?> {
            val handle = FirstAnswer.during(times.Wait("k", 500)) {
                HttpClient.streamPost("http://127.0.0.1:${server.address.port}$path", "{}")
            }
            return try { List(count) { handle.readLine() } } finally { handle.close() }
        }
        try {
            assertThrows(SocketTimeoutException::class.java) { lines("/lost", 1) }
            assertThrows(SocketTimeoutException::class.java) { lines("/headers", 1) }
            assertThrows("another failure stays what it is", java.io.IOException::class.java) { lines("/closed", 1) }.let { assertFalse(it is SocketTimeoutException) }
            assertEquals(listOf("one", "two"), lines("/thinks", 2))
            assertNull("nothing stays behind for the next request", FirstAnswer.bound())
        } finally {
            release.countDown()
            server.stop(0)
        }
    }

    @Test
    fun `after a request that got no answer the next one takes a new connection`() {
        val release = CountDownLatch(1)
        val from = java.util.concurrent.ConcurrentLinkedQueue<Int>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
        server.createContext("/lost") { release.await() }
        server.createContext("/fine") {
            it.requestBody.readBytes()
            from += it.remoteAddress.port
            it.sendResponseHeaders(200, 3)
            it.responseBody.apply { write("ok\n".toByteArray()); close() }
        }
        server.start()
        fun open(path: String) = HttpClient.streamPost("http://127.0.0.1:${server.address.port}$path", "{}")
        fun fine() = open("/fine").run { assertEquals("ok", readLine()); assertNull(readLine()); close() }
        try {
            fine()
            // Takes the idle connection. This one is alive again right after it.
            val scope = com.newoether.agora.viewmodel.StreamScope()
            val stuck = Thread { runCatching { HttpClient.streamPost("http://127.0.0.1:${server.address.port}/lost", "{}", scope = scope) } }
            stuck.start()
            Thread.sleep(300)
            fine()
            fine()
            assertEquals("a good connection is used again", 2, from.toSet().size)
            scope.cancelAll()
            stuck.join(5_000)
            assertFalse("Stop ends it", stuck.isAlive)
            fine()
            assertEquals("nothing from before", 3, from.toSet().size)
        } finally {
            release.countDown()
            server.stop(0)
        }
    }
}
