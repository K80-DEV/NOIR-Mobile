package com.newoether.agora.data

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.ZipEntry
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream

/**
 * Streams version 5 archive entries from single-record iterators. No caller-visible step ever
 * materialises the whole snapshot: each conversation entry is assembled while its already
 * rewritten records stream past, byte-equivalent to the previous per-entry JsonObject assembly.
 *
 * Conversation items and media are added as raw entries with precomputed sizes and CRCs, so the
 * CRC of their stored bytes is known and recorded in [NativeBackupFormat.RAW_CHECKSUMS_ENTRY].
 */
internal object NativeBackupV5Writer {
    private val CONVERSATION_OPEN = "{\"conversations\":[".encodeToByteArray()
    private val RUNS_SEPARATOR = "],\"runs\":[".encodeToByteArray()
    private val MESSAGES_SEPARATOR = "],\"messages\":[".encodeToByteArray()
    private val LOOPS_SEPARATOR = "],\"loops\":[".encodeToByteArray()
    private val ARRAY_CLOSE = "]}".encodeToByteArray()
    private val TASKS_OPEN = "{\"tasks\":[".encodeToByteArray()
    private val RECORD_SEPARATOR = ','.code
    private const val BUFFER_BYTES = 256 * 1024
    private const val ENTRY_BUFFER_BYTES = 64 * 1024
    /** Level 3 deflates JSON about twice as fast as the default level for roughly 12% more bytes. */
    internal const val ENTRY_DEFLATE_LEVEL = 3

    /** Raw-copies an unchanged conversation item and its referenced media from the baseline. */
    fun copyConversationFromBaseline(
        zip: ZipArchiveOutputStream,
        baseline: NativeBackupV5Baseline,
        baselineEntry: NativeConversationIndexEntry,
        copiedMedia: MutableSet<String>,
        checksums: MutableMap<String, Long>,
    ): NativeConversationIndexEntry {
        baseline.copyRaw(baselineEntry.entry, zip, checksums)
        baselineEntry.mediaEntries.forEach { media ->
            if (copiedMedia.add(media)) baseline.copyRaw(media, zip, checksums)
        }
        return baselineEntry
    }

    /** One finished `conv/items/<hex-id>.json` entry that waits for its place in the archive. */
    class PackedConversation(
        val index: NativeConversationIndexEntry,
        private val size: Long,
        private val crc: Long,
        private val deflated: ScratchOutput,
    ) : Closeable {
        fun writeTo(zip: ZipArchiveOutputStream, checksums: MutableMap<String, Long>): NativeConversationIndexEntry {
            zip.addDeflated(index.entry, size, crc, deflated)
            checksums[index.entry] = deflated.checksum
            return index
        }

        override fun close() = deflated.close()
    }

    /**
     * Builds one conversation entry from streamed records, on any thread. The callers supply
     * already archive-rewritten JSON, and [mediaEntries] lists the media entries this payload
     * references so an incremental baseline can raw-copy them later. It is read when the records are through.
     */
    fun packConversation(
        conversationId: String,
        dataChangedAt: Long,
        conversationJson: String,
        runs: Iterator<String>,
        messages: Iterator<String>,
        loops: Iterator<String>,
        mediaEntries: Set<String>,
        settingsDigest: String?,
        scratchDir: File,
    ): PackedConversation {
        val scratch = ScratchOutput(scratchDir)
        val deflater = Deflater(ENTRY_DEFLATE_LEVEL, true)
        try {
            val deflating = DeflaterOutputStream(scratch, deflater, ENTRY_BUFFER_BYTES)
            val plain = CountingCrcOutputStream(deflating)
            val output = BufferedOutputStream(plain, ENTRY_BUFFER_BYTES)
            output.writeConversation(conversationJson, runs, messages, loops)
            output.flush()
            deflating.finish()
            val index = indexEntry(conversationId, dataChangedAt, mediaEntries, settingsDigest)
            return PackedConversation(index, plain.count, plain.crc.value, scratch)
        } catch (failure: Throwable) {
            scratch.close()
            throw failure
        } finally {
            deflater.end()
        }
    }

    /** The same entry as [packConversation] makes, for a conversation so long that several cores should share it. */
    fun writeLongConversation(
        blocks: BlockZip,
        checksums: MutableMap<String, Long>,
        conversationId: String,
        dataChangedAt: Long,
        conversationJson: String,
        runs: Iterator<String>,
        messages: Iterator<String>,
        loops: Iterator<String>,
        mediaEntries: Set<String>,
        settingsDigest: String?,
    ): NativeConversationIndexEntry {
        val name = NativeBackupFormat.conversationEntry(conversationId)
        val entry = blocks.entry(name) { checksums[name] = it }
        BufferedOutputStream(entry, ENTRY_BUFFER_BYTES).run {
            writeConversation(conversationJson, runs, messages, loops)
            // Not closed after a failure: half a conversation must not look like a whole one.
            close()
        }
        return indexEntry(conversationId, dataChangedAt, mediaEntries, settingsDigest)
    }

    private fun indexEntry(id: String, dataChangedAt: Long, media: Set<String>, settingsDigest: String?) =
        NativeConversationIndexEntry(
            id = id,
            dataChangedAt = dataChangedAt,
            entry = NativeBackupFormat.conversationEntry(id),
            mediaEntries = media.sorted(),
            settingsDigest = settingsDigest,
        )

    private fun OutputStream.writeConversation(
        conversation: String,
        runs: Iterator<String>,
        messages: Iterator<String>,
        loops: Iterator<String>,
    ) {
        write(CONVERSATION_OPEN)
        writeJson(conversation)
        write(RUNS_SEPARATOR)
        writeRecords(runs)
        write(MESSAGES_SEPARATOR)
        writeRecords(messages)
        write(LOOPS_SEPARATOR)
        writeRecords(loops)
        write(ARRAY_CLOSE)
    }

    /**
     * Adds already compressed media without deflating it again. [size] and [crc] come from a
     * first read of the same source; the bytes of [input] are checked against them while copied,
     * so a source that changed in between fails the export instead of storing a corrupt entry.
     */
    fun writeStoredEntry(
        zip: ZipArchiveOutputStream,
        name: String,
        input: InputStream,
        size: Long,
        crc: Long,
        checksums: MutableMap<String, Long>,
    ) {
        val entry = ZipArchiveEntry(name).apply {
            method = ZipEntry.STORED
            this.size = size
            compressedSize = size
            this.crc = crc
        }
        val verifying = CountingCrcInputStream(BufferedInputStream(input, BUFFER_BYTES))
        verifying.use { zip.addRawArchiveEntry(entry, it) }
        if (verifying.count != size || verifying.crc.value != crc) {
            throw IOException("Media changed while it was being backed up: $name")
        }
        checksums[name] = crc
    }

    /** Writes `conv/tasks.json` from raw task records. */
    fun writeTasksEntry(zip: ZipArchiveOutputStream, tasks: Iterator<String>) {
        zip.putArchiveEntry(ZipArchiveEntry(NativeBackupFormat.TASKS_ENTRY))
        zip.write(TASKS_OPEN)
        zip.writeRecords(tasks)
        zip.write(ARRAY_CLOSE)
        zip.closeArchiveEntry()
    }

    /** Writes `conv/index.json` describing every emitted conversation entry. */
    fun writeConversationIndex(zip: ZipArchiveOutputStream, index: List<NativeConversationIndexEntry>) {
        zip.putArchiveEntry(ZipArchiveEntry(NativeBackupFormat.CONVERSATION_INDEX_ENTRY))
        zip.writeJson(Json.encodeToString(NativeConversationIndex(index)))
        zip.closeArchiveEntry()
    }

    /** Writes the raw checksums of every conversation item and media entry in this archive. */
    fun writeRawChecksums(zip: ZipArchiveOutputStream, checksums: Map<String, Long>) {
        zip.putArchiveEntry(ZipArchiveEntry(NativeBackupFormat.RAW_CHECKSUMS_ENTRY))
        zip.writeJson(Json.encodeToString(NativeBackupRawChecksums(checksums.toSortedMap())))
        zip.closeArchiveEntry()
    }

    private fun OutputStream.writeRecords(records: Iterator<String>) {
        var first = true
        while (records.hasNext()) {
            if (!first) write(RECORD_SEPARATOR)
            first = false
            writeJson(records.next())
        }
    }

    private fun OutputStream.writeJson(value: String) {
        write(value.encodeToByteArray())
    }
}

/** Counts and checksums every byte written through it. */
private class CountingCrcOutputStream(output: OutputStream) : FilterOutputStream(output) {
    val crc = CRC32()
    var count = 0L
        private set

    override fun write(b: Int) {
        out.write(b)
        crc.update(b)
        count++
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        out.write(b, off, len)
        crc.update(b, off, len)
        count += len
    }
}

/** Counts and checksums every byte read through it. */
private class CountingCrcInputStream(input: InputStream) : java.io.FilterInputStream(input) {
    val crc = CRC32()
    var count = 0L
        private set

    override fun read(): Int {
        val value = super.read()
        if (value >= 0) {
            crc.update(value)
            count++
        }
        return value
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val read = super.read(b, off, len)
        if (read > 0) {
            crc.update(b, off, read)
            count += read
        }
        return read
    }

    override fun skip(n: Long): Long = throw IOException("Skipping is not supported")

    override fun markSupported(): Boolean = false
}
