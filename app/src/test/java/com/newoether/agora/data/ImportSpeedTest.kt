package com.newoether.agora.data

import android.content.Context
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.data.local.ChatDatabase
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ImportSpeedTest {
    /** Gives the data in pieces, so that every token is cut in two somewhere. */
    private class Pieces(private val data: ByteArray, private val size: Int) : InputStream() {
        private var at = 0
        override fun read(): Int = if (at == data.size) -1 else data[at++].toInt() and 0xff
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (at == data.size) return -1
            val count = minOf(size, len, data.size - at)
            data.copyInto(b, off, at, at + count)
            at += count
            return count
        }
    }

    private fun split(vararg chats: String, piece: Int = 7): Map<String, String> {
        val bytes = listOf("messages", "runs").associateWith { ByteArrayOutputStream() }
        val outputs = bytes.mapValues { JsonArrayOutput(it.value) }
        chats.forEach { NativeGraphSplitter(Pieces(it.encodeToByteArray(), piece)).split(outputs) }
        outputs.values.forEach { it.end() }
        return bytes.mapValues { it.value.toString("UTF-8") }
    }

    @Test fun arraysAreCopiedUnchangedWhereverTheDataIsCut() {
        val first = """ {"other":{"messages":[1,"]}"]},"n":-1.5e3,"t":true , "z" : null,"messages" : [ {"text":"a \"]}\\\\"},[],"ü😀\\" ] ,"s":"\\\"x","runs":[]}"""
        val second = """{"messages":[],"runs":[{"a":1},2]}"""
        val third = """{"messages":[{"b":[[{}]]}]}"""
        for (piece in 1..60) {
            val result = split(first, second, third, "{}", " { } ", piece = piece)
            assertEquals(
                Json.parseToJsonElement("""[{"text":"a \"]}\\\\"},[],"ü😀\\",{"b":[[{}]]}]"""),
                Json.parseToJsonElement(result.getValue("messages")),
            )
            assertEquals("""[{"a":1},2]""", result["runs"])
        }
    }

    @Test fun randomChatsSurvive() {
        val random = Random(4)
        fun text() = buildString { repeat(random.nextInt(12)) { append("a\"\\{}[],:\n é😀"[random.nextInt(13)]) } }
            .filterNot(Char::isSurrogate)
        fun value(depth: Int): Any? = when (random.nextInt(if (depth > 3) 4 else 6)) {
            0 -> text(); 1 -> random.nextInt(); 2 -> random.nextBoolean(); 3 -> null
            4 -> List(random.nextInt(4)) { value(depth + 1) }
            else -> List(random.nextInt(4)) { text() to value(depth + 1) }.toMap()
        }
        fun json(value: Any?): String = when (value) {
            is Map<*, *> -> value.entries.joinToString(",", "{", "}") { (k, v) -> json(k) + ":" + json(v) }
            is List<*> -> value.joinToString(",", "[", "]") { json(it) }
            is String -> Json.encodeToString(value)
            else -> value.toString()
        }
        repeat(400) {
            val chat = json(mapOf("x" to value(0), "messages" to List(random.nextInt(4)) { value(0) }, "y" to value(0), "runs" to List(2) { value(1) }))
            val parsed = Json.parseToJsonElement(chat) as JsonObject
            split(chat, piece = 1 + random.nextInt(40)).forEach { (name, array) ->
                assertEquals(parsed[name], Json.parseToJsonElement(array))
            }
        }
    }

    @Test fun damagedChatsAreRefused() {
        for (chat in listOf("", "[", "{", "{\"messages\":[1", "{\"messages\":[\"a]}", "{\"messages\":1}", "{\"a\" 1}", "{\"a\":,}", "{\"a\":1 \"b\":2}", "{\"a\":\"x")) {
            assertThrows(chat, IOException::class.java) { split(chat) }
        }
    }

    @Test fun theDatabaseGetsMemoryThatFitsThePhoneAndGivesItBack() = runBlocking {
        val mb = 1024L * 1024
        assertEquals(8 * 1024, ImportDatabaseCache.kibFor(8192 * mb, 4096 * mb, lowMemory = true))
        assertEquals(8 * 1024, ImportDatabaseCache.kibFor(512 * mb, 100 * mb, lowMemory = false))
        assertEquals(32 * 1024, ImportDatabaseCache.kibFor(2048 * mb, 1024 * mb, lowMemory = false))
        assertEquals(25 * 1024, ImportDatabaseCache.kibFor(8192 * mb, 100 * mb, lowMemory = false))
        assertEquals(64 * 1024, ImportDatabaseCache.kibFor(16384 * mb, 9000 * mb, lowMemory = false))
        val database = ChatDatabase.build(ApplicationProvider.getApplicationContext<Context>())
        fun size() = database.openHelper.writableDatabase.query("PRAGMA cache_size").use { it.moveToFirst(); it.getLong(0) }
        try {
            database.withTransaction {
                val before = size()
                ImportDatabaseCache.use(database, 32 * 1024) { assertEquals(-32L * 1024, size()) }
                assertEquals(before, size())
                assertTrue(runCatching { ImportDatabaseCache.use(database, 9000) { error("stop") } }.isFailure)
                assertEquals(before, size())
            }
        } finally {
            database.close()
        }
    }
}
