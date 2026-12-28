package com.newoether.agora.data

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream
import kotlin.random.Random
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Packs and writes one conversation, as an export does it with several at once. */
internal fun writeConversationEntry(
    zip: ZipArchiveOutputStream, conversationId: String, dataChangedAt: Long, conversationJson: String, runs: Iterator<String>,
    messages: Iterator<String>, loops: Iterator<String>, mediaEntries: Set<String>, scratchDir: File, checksums: MutableMap<String, Long>,
) = NativeBackupV5Writer.packConversation(
    conversationId, dataChangedAt, conversationJson, runs, messages, loops, mediaEntries, null, scratchDir,
).use { it.writeTo(zip, checksums) }

class ExportWorkersTest {
    @get:Rule val temp = TemporaryFolder()

    private class Piece(val number: Int, private val open: AtomicInteger) : Closeable {
        init { open.incrementAndGet() }
        override fun close() { open.decrementAndGet() }
    }

    @Test fun resultsComeInOrderAndOnlyAFewWait() {
        val open = AtomicInteger()
        val most = AtomicInteger()
        val taken = mutableListOf<Int>()
        ExportWorkers<Piece>(3) { taken += it.number; most.set(maxOf(most.get(), open.get())) }.use { workers ->
            repeat(50) { n -> workers.add { Thread.sleep((n * 7 % 5).toLong()); Piece(n, open) } }
            workers.finish()
        }
        assertEquals((0 until 50).toList(), taken)
        assertEquals(0, open.get())
        assertTrue("${most.get()}", most.get() <= 6)
    }

    @Test fun aFailureComesOutAndNothingStaysOpen() {
        val open = AtomicInteger()
        val failure = assertThrows(IOException::class.java) {
            ExportWorkers<Piece>(3) { }.use { workers ->
                repeat(20) { n -> workers.add { if (n == 4) throw IOException("full") else Piece(n, open) } }
                workers.finish()
            }
        }
        assertEquals("full", failure.message)
        assertEquals(0, open.get())
    }

    private fun unzip(bytes: ByteArray) = ZipInputStream(bytes.inputStream()).use { zip ->
        generateSequence { zip.nextEntry }.map { it.name to zip.readBytes() }.toMap()
    }

    @Test fun longEntriesComeBackWhole() {
        val text = buildString { repeat(400_000) { append("line ").append(it).append('\n') } }.toByteArray()
        val packed = Random(1).nextBytes(3_500_000)
        val files = mapOf("empty" to ByteArray(0), "one" to byteArrayOf(7), "text" to text, "exact" to text.copyOf(2 shl 20),
            "packed" to packed, "mixed" to text + packed + text)
        val sink = ByteArrayOutputStream()
        val scratch = temp.newFolder()
        ZipArchiveOutputStream(sink).use { zip ->
            BlockZip(zip, scratch).use { blocks ->
                for ((name, bytes) in files) blocks.entry(name).use { out ->
                    var from = 0
                    while (from < bytes.size) { val n = minOf(77_777, bytes.size - from); out.write(bytes, from, n); from += n }
                }
            }
        }
        val back = unzip(sink.toByteArray())
        assertEquals(files.keys, back.keys)
        for ((name, bytes) in files) assertArrayEquals(name, bytes, back[name])
        assertTrue("${sink.size()}", sink.size() < 2 * packed.size + text.size)
        assertEquals("no scratch file stays", 0, scratch.list()!!.size)
    }

    @Test fun aStoppedExportLeavesNoScratchFile() {
        val scratch = temp.newFolder()
        assertThrows(IOException::class.java) {
            ZipArchiveOutputStream(ByteArrayOutputStream()).let { zip ->
                BlockZip(zip, scratch).use { blocks ->
                    val out = blocks.entry("x")
                    repeat(40) { out.write(Random(it).nextBytes(1 shl 20)) }
                    throw IOException("stopped")
                }
            }
        }
        assertEquals(0, scratch.list()!!.size)
    }
}
