package com.newoether.agora.data

import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.RandomAccessFile
import java.nio.channels.Channels
import java.nio.channels.OverlappingFileLockException
import com.newoether.agora.data.local.MessageEntity
import java.io.SequenceInputStream
import java.nio.file.Files
import java.util.Collections
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

internal interface NativeGraphEntrySource {
    fun has(name: String): Boolean
    fun bytes(name: String): ByteArray?
    fun stream(name: String): InputStream?
}

internal class NativeConversationGraphSource private constructor(
    private val archive: NativeGraphEntrySource,
    private val legacyEntry: String?,
    private val spool: Spool?,
    private val cacheDir: File,
) : Closeable {
    private val handedOut = mutableListOf<InputStream>()

    /** Messages are most of the data, and no reader needs them together with the rest. */
    enum class Part { MESSAGES, HEADERS }

    /** [part] skips what its reader does not need, where the backup allows that. */
    fun open(part: Part? = null): InputStream {
        val stream = legacyEntry?.let {
            checkNotNull(archive.stream(it))
        } ?: checkNotNull(spool).open(GRAPH_FIELDS.filter { part == null || (it == "messages") == (part == Part.MESSAGES) })
        synchronized(handedOut) { handedOut += stream }
        return stream
    }

    /**
     * All messages as one JSON array, or null if the backup keeps them together with everything else.
     * [onRead] gets the part that has been read, a hundred times at most.
     */
    fun openMessages(onRead: (Float) -> Unit = {}): InputStream? {
        val file = spool?.part("messages") ?: return null
        val stream = CountedInput(file.inputStream(), file.length(), onRead)
        synchronized(handedOut) { handedOut += stream }
        return stream
    }

    private class CountedInput(input: InputStream, private val size: Long, private val onRead: (Float) -> Unit) : FilterInputStream(input) {
        private var count = 0L
        private var step = 0L

        private fun add(read: Int): Int {
            if (read > 0) count += read
            if (count * 100 / size.coerceAtLeast(1) > step) {
                step = count * 100 / size
                onRead(count.toFloat() / size)
            }
            return read
        }

        override fun read(): Int = super.read().also { if (it >= 0) add(1) }
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int = add(super.read(bytes, offset, length))
    }

    /**
     * Decode and restore archive records before acquiring the writer. This private, transient
     * stream contains only objects written by this process; it is never an archive input format.
     * reset() prevents the serialization handle table retaining the entire imported history.
     */
    suspend fun <T> withPreparedMessages(
        prepare: suspend ((MessageEntity) -> Unit) -> Unit,
        commit: suspend (Sequence<MessageEntity>) -> T,
    ): T {
        val (file, access) = openPreparedFile(cacheDir)
        try {
            // On Android an unlinked open file survives only until its last handle closes,
            // including process death. Hosts that cannot unlink open files use the lock recovery below.
            file.delete()
            val channel = access.channel
            val outputStream = object : FilterOutputStream(Channels.newOutputStream(channel)) {
                override fun write(bytes: ByteArray, offset: Int, length: Int) = out.write(bytes, offset, length)
                override fun close() = flush()
            }
            ObjectOutputStream(outputStream.buffered()).use { output ->
                prepare { message ->
                    output.writeObject(message)
                    output.reset()
                }
                output.writeObject(null)
            }
            channel.position(0)
            val inputStream = object : FilterInputStream(Channels.newInputStream(channel)) {
                override fun close() = Unit
            }
            return ObjectInputStream(inputStream.buffered()).use { input ->
                commit(sequence {
                    while (true) {
                        val message = input.readObject() ?: break
                        yield(message as MessageEntity)
                    }
                })
            }
        } finally {
            try { access.close() } finally { file.delete() }
        }
    }

    override fun close() {
        synchronized(handedOut) {
            handedOut.forEach { stream -> runCatching { stream.close() } }
            handedOut.clear()
        }
        spool?.delete()
    }
    /**
     * The merged v5 graph, kept as one JSON array file per field. Reading it chains the arrays
     * under their field names, so each item is decompressed once however often the graph is read.
     */
    private class Spool(private val directory: File) {
        fun part(field: String): File = File(directory, "$field.json")
        fun open(fields: List<String>): InputStream {
            val pieces = mutableListOf<InputStream>()
            try {
                fields.forEachIndexed { index, field ->
                    val separator = if (index == 0) "{" else ","
                    pieces += ByteArrayInputStream("$separator\"$field\":".encodeToByteArray())
                    pieces += part(field).inputStream()
                }
                pieces += ByteArrayInputStream("}".encodeToByteArray())
            } catch (error: Throwable) {
                pieces.forEach { runCatching { it.close() } }
                throw error
            }
            return SequenceInputStream(Collections.enumeration(pieces))
        }
        fun delete() {
            if (!directory.deleteRecursively()) directory.deleteOnExit()
        }
    }

    companion object {
        private val preparedFileGuard = Any()
        private const val PREPARED_PREFIX = "agora-import-messages-"

        /** Only our unlocked temporary files are disposable; another active import keeps its lock. */
        private fun openPreparedFile(cacheDir: File): Pair<File, RandomAccessFile> = synchronized(preparedFileGuard) {
            cacheDir.listFiles { file ->
                file.isFile && file.name.startsWith(PREPARED_PREFIX) && file.name.endsWith(".bin") &&
                    !Files.isSymbolicLink(file.toPath())
            }.orEmpty().forEach { stale ->
                val unused = runCatching {
                    RandomAccessFile(stale, "rw").use { access ->
                        val lock = try { access.channel.tryLock() } catch (_: OverlappingFileLockException) { null }
                        if (lock == null) false else { lock.release(); true }
                    }
                }.getOrDefault(false)
                if (unused) stale.delete()
            }
            val file = File.createTempFile(PREPARED_PREFIX, ".bin", cacheDir)
            var access: RandomAccessFile? = null
            try {
                access = RandomAccessFile(file, "rw")
                access.channel.lock()
                file to access
            } catch (error: Throwable) {
                access?.close()
                file.delete()
                throw error
            }
        }

        fun open(
            archive: NativeGraphEntrySource,
            version: Int,
            cacheDir: File,
            skippedChats: Set<String> = emptySet(),
            /** Gets the name of each entry that has been read. */
            onRead: (String) -> Unit = {},
        ): NativeConversationGraphSource {
            if (version < 5) {
                require(archive.has(NativeBackupFormat.CONVERSATIONS_ENTRY))
                return NativeConversationGraphSource(
                    archive, NativeBackupFormat.CONVERSATIONS_ENTRY, null, cacheDir,
                )
            }
            val index = archive.bytes(NativeBackupFormat.CONVERSATION_INDEX_ENTRY)
                ?.decodeToString()
                ?.let { Json.decodeFromString<NativeConversationIndex>(it) }
                ?: error("${NativeBackupFormat.CONVERSATION_INDEX_ENTRY} is missing")
            val spool = Spool(Files.createTempDirectory(cacheDir.toPath(), "agora-import-v5-").toFile())
            val outputs = mutableMapOf<String, JsonArrayOutput>()
            try {
                val seenIds = mutableSetOf<String>()
                index.conversations.forEach { item ->
                    require(seenIds.add(item.id)) { "Duplicate conversation id in index" }
                    require(item.entry == NativeBackupFormat.conversationEntry(item.id)) {
                        "Index entry ${item.entry} does not match id ${item.id}"
                    }
                }
                GRAPH_FIELDS.forEach { field ->
                    outputs[field] = JsonArrayOutput(spool.part(field).outputStream().buffered(SPOOL_BUFFER_BYTES))
                }
                // One pass per item: every field is routed to its own array file.
                val chatFields = outputs - "tasks"
                index.conversations.forEach { item ->
                    if (item.id in skippedChats) return@forEach
                    archive.stream(item.entry)?.use { NativeGraphSplitter(it).split(chatFields) }
                        ?: error("${item.entry} is missing")
                    onRead(item.entry)
                }
                archive.stream(NativeBackupFormat.TASKS_ENTRY)?.use {
                    NativeGraphSplitter(it).split(mapOf("tasks" to outputs.getValue("tasks")))
                } ?: error("${NativeBackupFormat.TASKS_ENTRY} is missing")
                GRAPH_FIELDS.forEach { field ->
                    outputs.remove(field)!!.end()
                }
                return NativeConversationGraphSource(archive, null, spool, cacheDir)
            } catch (error: Throwable) {
                outputs.values.forEach { runCatching { it.close() } }
                spool.delete()
                throw error
            }
        }
        private const val SPOOL_BUFFER_BYTES = 256 * 1024
        private val GRAPH_FIELDS = listOf("conversations", "runs", "messages", "loops", "tasks")
    }
}
