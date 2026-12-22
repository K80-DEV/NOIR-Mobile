package com.newoether.agora.sync.noir

import com.newoether.agora.data.NativeBackupFormat
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** One file of a chat archive as `[SHA-256, byte count]` pieces. The pairs are JSON arrays on the wire. */
@Serializable
internal data class NoirMember(val name: String, val pieces: List<List<JsonPrimitive>>)

@Serializable
internal data class NoirManifest(val members: List<NoirMember>)

internal data class NoirPiece(val hash: String, val size: Int)

internal fun NoirMember.list(): List<NoirPiece> = pieces.map { NoirPiece(it[0].content, it[1].content.toInt()) }

/**
 * Splits chat archives into pieces that both sides name by content, so a sync only transfers what
 * the other side lacks. JSON is cut before records chosen by their content: a new message then
 * changes one piece and the rest keep their names. NOIR uses the same rule.
 */
internal object NoirPieces {
    const val PIECE = 1024 * 1024
    private const val MIN_JSON = 32 * 1024
    private const val LOOKAHEAD = 64
    private val RECORD = "{\"id\":\"".encodeToByteArray()

    /** Reads every piece of [archive] in order. The byte array is only valid during the call. */
    suspend fun forEach(archive: File, use: suspend (member: String, piece: NoirPiece, bytes: ByteArray) -> Unit) {
        ZipFile(archive).use { zip ->
            for (entry in zip.entries()) {
                // These checksums describe the compressed ZIP, which is not what gets transferred.
                if (entry.name == NativeBackupFormat.RAW_CHECKSUMS_ENTRY) continue
                zip.getInputStream(entry).use { input ->
                    split(input, entry.name.endsWith(".json")) { bytes ->
                        currentCoroutineContext().ensureActive()
                        use(entry.name, NoirPiece(hash(bytes), bytes.size), bytes)
                    }
                }
            }
        }
    }

    suspend fun split(input: InputStream, json: Boolean, emit: suspend (ByteArray) -> Unit) {
        val buffer = ByteArray(PIECE + LOOKAHEAD)
        var length = 0
        while (true) {
            while (length < buffer.size) {
                val count = input.read(buffer, length, buffer.size - length)
                if (count < 0) break
                length += count
            }
            if (length == 0) return
            val cut = if (json) jsonCut(buffer, length) else minOf(length, PIECE)
            emit(buffer.copyOf(cut))
            buffer.copyInto(buffer, 0, cut, length)
            length -= cut
        }
    }

    private fun jsonCut(buffer: ByteArray, length: Int): Int {
        val end = minOf(length, PIECE)
        for (at in MIN_JSON..end - RECORD.size) {
            if (!RECORD.indices.all { buffer[at + it] == RECORD[it] }) continue
            val crc = CRC32().apply { update(buffer, at, minOf(LOOKAHEAD, length - at)) }
            if (crc.value and 3L == 0L) return at
        }
        return end
    }

    fun hash(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** Appends one piece as a 4-byte length and its zlib data. */
    fun writeFrame(output: ByteArrayOutputStream, bytes: ByteArray) {
        val deflater = Deflater(Deflater.BEST_SPEED)
        try {
            deflater.setInput(bytes)
            deflater.finish()
            val packed = ByteArrayOutputStream(bytes.size / 2 + LOOKAHEAD)
            val chunk = ByteArray(64 * 1024)
            while (!deflater.finished()) packed.write(chunk, 0, deflater.deflate(chunk))
            for (shift in intArrayOf(24, 16, 8, 0)) output.write(packed.size() ushr shift)
            packed.writeTo(output)
        } finally {
            deflater.end()
        }
    }

    /** Unpacks a reply that must hold exactly [pieces], in order, and checks each against its hash. */
    fun readFrames(reply: ByteArray, pieces: List<NoirPiece>, use: (NoirPiece, ByteArray) -> Unit) {
        var at = 0
        for (piece in pieces) {
            if (reply.size - at < 4) throw IOException("NOIR sent an incomplete chat piece.")
            val size = (0 until 4).fold(0) { sum, index -> (sum shl 8) or (reply[at + index].toInt() and 0xff) }
            at += 4
            if (size <= 0 || size > reply.size - at) throw IOException("NOIR sent an incomplete chat piece.")
            val inflater = Inflater()
            val bytes = ByteArray(piece.size)
            val valid = try {
                inflater.setInput(reply, at, size)
                var filled = 0
                while (filled < bytes.size) {
                    val count = inflater.inflate(bytes, filled, bytes.size - filled)
                    if (count == 0) break
                    filled += count
                }
                filled == bytes.size && hash(bytes) == piece.hash
            } catch (failure: java.util.zip.DataFormatException) {
                false
            } finally {
                inflater.end()
            }
            if (!valid) throw IOException("NOIR sent a damaged chat piece.")
            use(piece, bytes)
            at += size
        }
    }

    /** Builds the archive that [manifest] describes from piece files in [folder]. */
    suspend fun join(manifest: NoirManifest, folder: File, target: File) {
        ZipOutputStream(target.outputStream().buffered()).use { zip ->
            zip.setLevel(Deflater.BEST_SPEED)
            for (member in manifest.members) {
                zip.putNextEntry(ZipEntry(member.name))
                for (piece in member.list()) {
                    currentCoroutineContext().ensureActive()
                    File(folder, piece.hash).inputStream().use { it.copyTo(zip) }
                }
                zip.closeEntry()
            }
        }
    }
}
