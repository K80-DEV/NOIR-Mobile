package com.newoether.agora.speech

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import com.newoether.agora.api.HttpClient
import com.newoether.agora.data.ModelDownloadSource
import com.newoether.agora.data.ModelUse
import com.newoether.agora.speech.OwnModelException.Reason
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.apache.commons.compress.archivers.ArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.zip.GZIPInputStream

private const val MOST_BYTES = 8L * 1024 * 1024 * 1024
private const val MOST_FILES = 20_000
private const val SPARE_BYTES = 64L * 1024 * 1024
private const val BUFFER = 256 * 1024
private val ARCHIVE_END = Regex("""\.(zip|tar|tar\.bz2|tbz2?|tar\.gz|tgz|onnx|ort|litertlm|task|tflite)$""", RegexOption.IGNORE_CASE)

/** Unpacks what the user picked into one directory. Archives may be ZIP, or TAR with or without bzip2 and gzip. */
internal class OwnModelUnpacker(
    private val directory: File,
    private val free: () -> Long = { StatFs(directory.path).availableBytes },
    private val onProgress: (Long) -> Unit = {},
) {
    private var written = 0L
    private var files = 0
    private var reported = 0L
    private val room = free()

    suspend fun add(name: String, source: InputStream) {
        val input = BufferedInputStream(source, BUFFER)
        input.mark(8)
        val head = ByteArray(4) { input.read().toByte() }
        input.reset()
        fun starts(vararg bytes: Int) = bytes.indices.all { head[it] == bytes[it].toByte() }
        when {
            starts('P'.code, 'K'.code, 3, 4) -> unpack(ZipArchiveInputStream(input))
            starts('B'.code, 'Z'.code, 'h'.code) -> unpack(TarArchiveInputStream(BufferedInputStream(BZip2CompressorInputStream(input, true), BUFFER)))
            starts(0x1F, 0x8B) -> unpack(TarArchiveInputStream(BufferedInputStream(GZIPInputStream(input, BUFFER), BUFFER)))
            name.endsWith(".tar", ignoreCase = true) -> unpack(TarArchiveInputStream(input))
            else -> write(name.substringAfterLast('/'), input)
        }
    }

    private suspend fun unpack(archive: ArchiveInputStream<*>) {
        while (true) {
            val entry = archive.nextEntry ?: return
            if (entry.isDirectory) continue
            // Links could lead out of the directory, and no model needs them.
            if (entry is TarArchiveEntry && (!entry.isFile || entry.isSymbolicLink || entry.isLink)) continue
            write(entry.name, archive)
        }
    }

    private suspend fun write(name: String, input: InputStream) {
        val parts = name.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || ".." in parts || parts.any { ',' in it || '\u0000' in it }) throw OwnModelException(Reason.UNSAFE)
        val last = parts.last().lowercase()
        if (parts[0] == "__MACOSX" || last.startsWith("._") || last.endsWith(".wav") || last.endsWith(".mp3") || last == "own.json" || last == ".revision") return
        if (++files > MOST_FILES) throw OwnModelException(Reason.TOO_LARGE)
        val target = File(directory, parts.joinToString("/"))
        if (!target.canonicalPath.startsWith(directory.canonicalPath + File.separator)) throw OwnModelException(Reason.UNSAFE)
        target.parentFile?.mkdirs()
        target.outputStream().use { output ->
            val buffer = ByteArray(BUFFER)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                written += count
                if (written > MOST_BYTES) throw OwnModelException(Reason.TOO_LARGE)
                if (written > room - SPARE_BYTES) throw OwnModelException(Reason.NO_SPACE)
                output.write(buffer, 0, count)
                if (written - reported >= 4L * 1024 * 1024) {
                    reported = written
                    onProgress(written)
                }
            }
        }
    }
}

/** Reads, recognises and tries a model. Nothing of it stays if one of these fails. */
internal suspend fun importOwnModel(
    context: Context, root: File, use: ModelUse, picked: List<Uri>,
    onProgress: (Long) -> Unit, onTrying: () -> Unit,
    attempt: suspend (OwnSpeechModel, File) -> Int = { _, directory -> tryOwnModel(context, directory) },
): OwnSpeechModel = withContext(Dispatchers.IO) {
    val id = OWN_MODEL_ID + UUID.randomUUID().toString().take(13)
    val directory = File(root, id)
    var done = false
    try {
        if (!directory.mkdirs()) throw OwnModelException(Reason.NO_SPACE)
        val names = picked.map { uri -> fileName(context, uri) }
        val unpacker = OwnModelUnpacker(directory, onProgress = onProgress)
        picked.forEachIndexed { index, uri ->
            (context.contentResolver.openInputStream(uri) ?: throw OwnModelException(Reason.FAILED)).use { unpacker.add(names[index], it) }
        }
        val files = directory.walkTopDown().filter { it.isFile }.associate { it.relativeTo(directory).path to it.length() }
        val folder = files.keys.map { it.substringBefore('/', "") }.distinct().singleOrNull().orEmpty()
        val title = folder.ifEmpty { (names.firstOrNull { ARCHIVE_END.containsMatchIn(it) } ?: names.first()).replace(ARCHIVE_END, "") }
        val found = recogniseOwn(id, title.take(60), use, files) { onnxNotes(File(directory, it)) }
        (files.keys - found.files.keys).forEach { File(directory, it).delete() }
        if (found.parts["words"] == ENGLISH_WORDS) fetchEnglishWords(File(directory, ENGLISH_WORDS), root)
        describeOwn(directory, found)
        onTrying()
        val voices = attempt(found, directory)
        val named = when {
            use != ModelUse.SPEAK || found.kind == OwnKind.LITERT_VOICE -> found
            voices > 1 && found.voices.size != voices -> found.copy(voices = List(voices.coerceAtMost(5_000)) { "${it + 1}" })
            else -> found
        }
        describeOwn(directory, named)
        File(directory, ".revision").writeText(OWN_REVISION)
        done = true
        named
    } catch (e: OwnModelException) {
        throw e
    } catch (e: java.io.IOException) {
        throw OwnModelException(Reason.FAILED, e.message.orEmpty().take(160))
    } finally {
        if (!done) directory.deleteRecursively()
    }
}

/** The same file that comes with the Kokoro voice, so it may already be here. */
private suspend fun fetchEnglishWords(target: File, root: File) {
    val kokoro = LocalTtsModels.builtIn(LocalTtsModels.KOKORO_ID)!!
    val file = kokoro.files.first { it.path == "lexicon-us-en.txt" }
    val there = root.walkTopDown().maxDepth(2).firstOrNull { it != target && it.name in setOf(file.path, ENGLISH_WORDS) && it.length() == file.size }
    if (there != null) {
        there.copyTo(target)
    } else {
        val request = Request.Builder().url(ModelDownloadSource.DEFAULT.ttsUrl(kokoro, file)).build()
        HttpClient.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw java.io.IOException("HTTP ${response.code}, ${file.path}")
            val body = response.body ?: throw java.io.IOException(file.path)
            target.outputStream().use { output ->
                val input = body.byteStream()
                val buffer = ByteArray(BUFFER)
                var left = file.size
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    left -= count
                    if (left < 0) break
                    output.write(buffer, 0, count)
                }
            }
        }
    }
    if (!verifiedModelFile(target, file.size, file.sha256)) throw java.io.IOException("Checksum mismatch for ${file.path}")
}

private fun fileName(context: Context, uri: Uri): String =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { row ->
        if (row.moveToFirst()) row.getString(0) else null
    } ?: uri.lastPathSegment.orEmpty().ifEmpty { "model" }
