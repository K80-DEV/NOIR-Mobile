package com.newoether.agora.data

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream

/**
 * Prepares pieces of an export on several cores. [take] gets the results on the calling thread and in the order of
 * [add], so the file looks as if one core had made it. Only a few pieces are in memory at the same time.
 */
internal class ExportWorkers<T : Closeable>(
    private val threads: Int = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 6),
    private val take: (T) -> Unit,
) : Closeable {
    private val pool = Executors.newFixedThreadPool(threads) { Thread(it, "export") }
    private val waiting = ArrayDeque<Future<T>>()

    fun add(job: () -> T) {
        if (waiting.size >= threads + 2) takeNext()
        waiting += pool.submit(job)
    }

    /** Waits for everything that was added so far. */
    fun finish() {
        while (waiting.isNotEmpty()) takeNext()
    }

    private fun takeNext() {
        val piece = try {
            waiting.removeFirst().get()
        } catch (failure: ExecutionException) {
            throw failure.cause ?: failure
        }
        piece.use(take)
    }

    /** After a failure or a stop, what was not taken is thrown away. */
    override fun close() {
        pool.shutdown()
        waiting.forEach { it.cancel(false) }
        pool.awaitTermination(1, TimeUnit.MINUTES)
        waiting.forEach { left -> if (!left.isCancelled) runCatching { left.get().close() } }
        waiting.clear()
    }
}

/** Keeps a little in memory and more than that in a file, which goes away with [close]. */
internal class ScratchOutput(private val directory: File, private val inMemory: Int = 1 shl 20) : OutputStream() {
    private var memory: ByteArrayOutputStream? = ByteArrayOutputStream()
    private var file: File? = null
    private var out: OutputStream? = null
    private val crc = CRC32()
    var size = 0L
        private set
    val checksum: Long get() = crc.value

    override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        val kept = memory
        if (kept != null && kept.size() + length <= inMemory) {
            kept.write(bytes, offset, length)
        } else {
            val target = out ?: FileOutputStream(File.createTempFile(SCRATCH_PREFIX, ".deflate", directory).also { file = it }).also { out = it }
            if (kept != null) {
                kept.writeTo(target)
                memory = null
            }
            target.write(bytes, offset, length)
        }
        crc.update(bytes, offset, length)
        size += length
    }

    fun input(): InputStream = memory?.let { ByteArrayInputStream(it.toByteArray()) }
        ?: BufferedInputStream(FileInputStream(checkNotNull(file)), 256 * 1024)

    override fun close() {
        out?.close()
        file?.delete()
        memory = null
    }

    companion object {
        const val SCRATCH_PREFIX = "agora-backup-entry-"
    }
}

/** Adds data that is already deflated. [size] and [crc] are those of the plain data. */
internal fun ZipArchiveOutputStream.addDeflated(name: String, size: Long, crc: Long, deflated: ScratchOutput) {
    val entry = ZipArchiveEntry(name).apply {
        method = ZipEntry.DEFLATED
        this.size = size
        compressedSize = deflated.size
        this.crc = crc
    }
    deflated.input().use { addRawArchiveEntry(entry, it) }
}

/**
 * Writes long entries whose blocks are deflated on several cores. A deflate stream may be put together from blocks that end
 * on a whole byte, so any ZIP program can read the result. Data that does not get smaller is only copied.
 */
internal class BlockZip(private val zip: ZipArchiveOutputStream, private val scratchDir: File) : Closeable {
    private class Block(val bytes: ByteArray, val length: Int) : Closeable {
        override fun close() = Unit
    }

    private var scratch: ScratchOutput? = null
    private val workers = ExportWorkers<Block> { checkNotNull(scratch).write(it.bytes, 0, it.length) }

    /** Only one entry can be open. It is written when it is closed; [onWritten] gets the CRC of the stored bytes. */
    fun entry(name: String, onWritten: (Long) -> Unit = {}): OutputStream = Entry(name, onWritten)

    private inner class Entry(private val name: String, private val onWritten: (Long) -> Unit) : OutputStream() {
        private val crc = CRC32()
        private var size = 0L
        private var block = ByteArray(BLOCK_BYTES)
        private var filled = 0
        private var open = true

        init {
            check(scratch == null)
            scratch = ScratchOutput(scratchDir)
        }

        override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            var from = offset
            val end = offset + length
            while (from < end) {
                if (filled == BLOCK_BYTES) send(last = false)
                val count = minOf(BLOCK_BYTES - filled, end - from)
                System.arraycopy(bytes, from, block, filled, count)
                filled += count
                from += count
            }
            crc.update(bytes, offset, length)
            size += length
        }

        private fun send(last: Boolean) {
            val (bytes, length) = block to filled
            workers.add { deflate(bytes, length, last) }
            block = ByteArray(if (last) 0 else BLOCK_BYTES)
            filled = 0
        }

        override fun close() {
            if (!open) return
            open = false
            send(last = true)
            workers.finish()
            checkNotNull(scratch).use {
                zip.addDeflated(name, size, crc.value, it)
                onWritten(it.checksum)
            }
            scratch = null
        }
    }

    override fun close() {
        workers.close()
        scratch?.close()
    }

    private companion object {
        const val BLOCK_BYTES = 1 shl 20
        const val SAMPLE_BYTES = 32 * 1024

        fun deflate(bytes: ByteArray, length: Int, last: Boolean): Block {
            val deflater = Deflater(if (shrinks(bytes, length)) NativeBackupV5Writer.ENTRY_DEFLATE_LEVEL else Deflater.NO_COMPRESSION, true)
            try {
                deflater.setInput(bytes, 0, length)
                if (last) deflater.finish()
                var out = ByteArray(length / 2 + 1024)
                var size = 0
                while (true) {
                    size += deflater.deflate(out, size, out.size - size, if (last) Deflater.NO_FLUSH else Deflater.SYNC_FLUSH)
                    // A buffer that is not full holds everything.
                    if (if (last) deflater.finished() else size < out.size) return Block(out, size)
                    out = out.copyOf(out.size + out.size / 2)
                }
            } finally {
                deflater.end()
            }
        }

        /** Tries the middle of the block, where a picture or an archive has no readable head. */
        fun shrinks(bytes: ByteArray, length: Int): Boolean {
            if (length <= SAMPLE_BYTES) return true
            val deflater = Deflater(Deflater.BEST_SPEED, true)
            try {
                deflater.setInput(bytes, (length - SAMPLE_BYTES) / 2, SAMPLE_BYTES)
                deflater.finish()
                return deflater.deflate(ByteArray(SAMPLE_BYTES - SAMPLE_BYTES / 25)).let { deflater.finished() }
            } finally {
                deflater.end()
            }
        }
    }
}
