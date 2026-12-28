package com.newoether.agora.data

import android.content.Context
import android.net.Uri
import com.newoether.agora.data.DataExporter.ExportChatEntity
import com.newoether.agora.model.AttachmentMeta
import com.newoether.agora.model.SelectedAttachment
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.CRC32
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream

/**
 * Writes the captured spool to the archive. Media goes straight into it, one conversation after the other, while the
 * text of several conversations is prepared and deflated at the same time. Only dedup maps plus the index remain
 * resident across conversations.
 */
internal class ConversationArchiveWriter(
    private val context: Context,
    private val zip: ZipArchiveOutputStream,
    private val spool: DataExporter.ExportedSpool,
    private val baseline: NativeBackupV5Baseline?,
    private val onConversationWritten: () -> Unit = {},
) {
    private val spoolReader = ExportSpoolReader(spool.file)
    private val scratchDir = context.cacheDir
    private val sourceToArchiveEntry = ConcurrentHashMap<String, String>()
    private val rawChecksums = mutableMapOf<String, Long>()
    private var imagesExported = 0
    private var missingResourceCount = 0
    private var sourceUnavailable = false

    /** What the media pass over one conversation found out for its text. */
    private class Media {
        val entries = linkedSetOf<String>()
        val images = mutableMapOf<String, List<String>>()
        val meta = mutableMapOf<String, String?>()
        var draftAttachments: String? = null
        var missing = 0
        var unavailable = false
    }

    private class Packed(
        val position: Int,
        val conversation: NativeBackupV5Writer.PackedConversation,
        val media: Media,
    ) : Closeable {
        override fun close() = conversation.close()
    }

    suspend fun write(): DataExporter.ExportResult {
        val index = arrayOfNulls<NativeConversationIndexEntry>(spool.index.conversations.size)
        val copiedBaselineMedia = linkedSetOf<String>()
        fun written(position: Int, entry: NativeConversationIndexEntry, media: Media) {
            // A source that could not be read counts at least once.
            val missing = if (media.unavailable) maxOf(1, media.missing) else media.missing
            missingResourceCount += missing
            index[position] = entry.copy(missingMedia = missing > 0)
            onConversationWritten()
        }
        ExportWorkers<Packed> { packed ->
            written(packed.position, packed.conversation.writeTo(zip, rawChecksums), packed.media)
        }.use { workers ->
            spool.index.conversations.forEachIndexed { position, conversation ->
                currentCoroutineContext().ensureActive()
                val baselineEntry = baseline?.indexEntry(conversation.id)
                    ?.takeIf { conversation.id in spool.reusedConversationIds }
                if (baselineEntry != null) {
                    index[position] = NativeBackupV5Writer.copyConversationFromBaseline(
                        zip = zip,
                        baseline = baseline,
                        baselineEntry = baselineEntry,
                        copiedMedia = copiedBaselineMedia,
                        checksums = rawChecksums,
                    )
                    onConversationWritten()
                } else {
                    val media = copyMedia(conversation)
                    if (conversation.slice.run { endOffset - startOffset } >= LONG_CONVERSATION_BYTES) {
                        workers.finish()
                        written(position, BlockZip(zip, scratchDir).use { writeLong(it, conversation, media) }, media)
                    } else {
                        workers.add { pack(position, conversation, media) }
                    }
                }
            }
            workers.finish()
        }

        NativeBackupV5Writer.writeTasksEntry(
            zip = zip,
            tasks = spoolReader.recordIterator(spool.index.taskSlices),
        )
        NativeBackupV5Writer.writeConversationIndex(zip, index.map(::checkNotNull))
        NativeBackupV5Writer.writeRawChecksums(zip, rawChecksums)
        return DataExporter.ExportResult(imagesExported = imagesExported, missingResourceCount = missingResourceCount)
    }

    /** The first pass over a conversation: its media goes into the archive. */
    private fun copyMedia(conversation: ExportSpoolConversation): Media {
        val media = Media()
        sourceUnavailable = false
        spoolReader.readRecords(conversation.slice) { type, raw ->
            when (type) {
                SNAPSHOT_CONVERSATION -> {
                    val attachments = Json.decodeFromString<ExportChatEntity>(raw)
                        .draftAttachments?.let { encoded ->
                            runCatching {
                                Json.decodeFromString<List<SelectedAttachment>>(encoded)
                            }.getOrNull()
                        } ?: return@readRecords
                    val archived = NativeBackupMediaPolicy.rewriteDraftAttachmentsForExport(
                        attachments = attachments,
                        archiveEntryForSource = trackedEntry(
                            NativeBackupFormat.DRAFT_MEDIA_PREFIX,
                            media.entries,
                        ),
                        onMissingResource = { media.missing++ },
                    )
                    media.draftAttachments = archived
                        .takeIf(List<SelectedAttachment>::isNotEmpty)
                        ?.let { Json.encodeToString(it) }
                }
                SNAPSHOT_MESSAGE -> {
                    if (!mayReferenceMedia(raw)) return@readRecords
                    val message = Json.decodeFromString<NativeExportMessageEntity>(raw)
                    val meta = message.attachmentMeta?.let {
                        runCatching { Json.decodeFromString<AttachmentMeta>(it) }.getOrNull()
                    }
                    meta?.items
                        ?.asSequence()
                        ?.filter { it.type == "video" && !it.unavailable }
                        ?.mapNotNull { it.originalUri }
                        ?.forEach { source ->
                            copySource(source, NativeBackupFormat.VIDEO_MEDIA_PREFIX, null)
                        }
                    NativeBackupMediaPolicy.fileSources(meta)
                        .forEach { copySource(it, NativeBackupFormat.FILE_MEDIA_PREFIX, null) }
                    if (message.images.isNotEmpty()) {
                        val oldToNewImageIndex = mutableMapOf<Int, Int>()
                        media.images[message.id] = message.images.mapIndexed { index, source ->
                            oldToNewImageIndex[index] = index
                            copySource(
                                source,
                                NativeBackupFormat.IMAGE_MEDIA_PREFIX,
                                media.entries,
                            )?.also { imagesExported++ }.orEmpty()
                        }
                        media.meta[message.id] =
                            NativeBackupMediaPolicy.rewriteAttachmentMetaForExport(
                                raw = message.attachmentMeta,
                                originalImageSources = message.images,
                                oldToNewImageIndex = oldToNewImageIndex,
                                archiveEntryForSource = trackedLookup(media.entries),
                                onMissingResource = { media.missing++ },
                            )
                    } else if (message.attachmentMeta != null) {
                        media.meta[message.id] =
                            NativeBackupMediaPolicy.rewriteAttachmentMetaForExport(
                                raw = message.attachmentMeta,
                                originalImageSources = emptyList(),
                                oldToNewImageIndex = emptyMap(),
                                archiveEntryForSource = trackedLookup(media.entries),
                                onMissingResource = { media.missing++ },
                            )
                    }

                    NativeBackupMediaPolicy.toolImagePaths(message.toolCallJson).forEach { source ->
                        if (copySource(source, NativeBackupFormat.IMAGE_MEDIA_PREFIX, null) != null) {
                            imagesExported++
                        }
                    }
                }
            }
        }
        media.unavailable = sourceUnavailable
        return media
    }

    /** What the second pass puts together: the rewritten records of a conversation. */
    private inner class Records(conversation: ExportSpoolConversation, media: Media) {
        var conversationJson: String? = null
        val runs = mutableListOf<String>()
        val loops = mutableListOf<String>()
        val messages = spoolReader.recordIterator(conversation.slice, SNAPSHOT_MESSAGE)
            .asSequence()
            .map { raw -> if (needsRewriting(raw)) rewrite(raw, media) else raw }
            .iterator()

        init {
            spoolReader.readRecords(conversation.slice) { type, raw ->
                when (type) {
                    SNAPSHOT_CONVERSATION -> {
                        val entity = Json.decodeFromString<ExportChatEntity>(raw)
                        conversationJson = Json.encodeToString(
                            entity.copy(draftAttachments = media.draftAttachments ?: entity.draftAttachments),
                        )
                    }
                    SNAPSHOT_RUN -> runs += raw
                    SNAPSHOT_LOOP -> loops += raw
                }
            }
        }
    }

    private fun writeLong(blocks: BlockZip, conversation: ExportSpoolConversation, media: Media): NativeConversationIndexEntry {
        val records = Records(conversation, media)
        return NativeBackupV5Writer.writeLongConversation(
            blocks = blocks,
            checksums = rawChecksums,
            conversationId = conversation.id,
            dataChangedAt = conversation.dataChangedAt,
            conversationJson = requireNotNull(records.conversationJson),
            runs = records.runs.iterator(),
            messages = records.messages,
            loops = records.loops.iterator(),
            mediaEntries = media.entries,
            settingsDigest = spool.settingsDigests[conversation.id],
        )
    }

    /** One conversation that is not long. It runs next to others. */
    private fun pack(position: Int, conversation: ExportSpoolConversation, media: Media): Packed {
        val records = Records(conversation, media)
        val packed = NativeBackupV5Writer.packConversation(
            conversationId = conversation.id,
            dataChangedAt = conversation.dataChangedAt,
            conversationJson = requireNotNull(records.conversationJson),
            runs = records.runs.iterator(),
            messages = records.messages,
            loops = records.loops.iterator(),
            mediaEntries = media.entries,
            settingsDigest = spool.settingsDigests[conversation.id],
            scratchDir = scratchDir,
        )
        return Packed(position, packed, media)
    }

    private fun rewrite(raw: String, media: Media): String {
        val message = Json.decodeFromString<NativeExportMessageEntity>(raw)
        return Json.encodeToString(
            message.copy(
                images = media.images[message.id] ?: emptyList(),
                toolCallJson = NativeBackupMediaPolicy.rewriteToolImagePathsForExport(
                    raw = message.toolCallJson,
                    archiveEntryForSource = trackedLookup(media.entries),
                    onMissingResource = { media.missing++ },
                ),
                attachmentMeta = if (message.id in media.meta) media.meta[message.id] else message.attachmentMeta,
            ),
        )
    }

    /** Copies [source] into the archive unless it is there already, and returns its entry. */
    private fun copySource(source: String, prefix: String, referenced: MutableSet<String>?): String? {
        if (source.isBlank()) return null
        val sourceKey = mediaSourceKey(source)
        sourceToArchiveEntry[sourceKey]?.let { entry ->
            referenced?.add(entry)
            return entry
        }
        val entry = archiveMediaEntry(prefix, source)
        if (!store(entry, source)) {
            sourceUnavailable = true
            return null
        }
        sourceToArchiveEntry[sourceKey] = entry
        referenced?.add(entry)
        return entry
    }

    /**
     * Media is already compressed, so it is stored as is. Its size and CRC have to be known first: what fits
     * into memory is read once, a larger source twice. False if it cannot be opened. A failure after
     * that still fails the export.
     */
    private fun store(entry: String, source: String): Boolean {
        val start = ByteArrayOutputStream()
        val crc = CRC32()
        var size = 0L
        (openImageStream(source) ?: return false).use { stream ->
            val buffer = ByteArray(MEDIA_BUFFER_BYTES)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                crc.update(buffer, 0, count)
                size += count
                if (size <= MEDIA_IN_MEMORY_BYTES) start.write(buffer, 0, count) else start.reset()
            }
        }
        val input = if (size <= MEDIA_IN_MEMORY_BYTES) start.toByteArray().inputStream() else openImageStream(source) ?: return false
        NativeBackupV5Writer.writeStoredEntry(
            zip = zip,
            name = entry,
            input = input,
            size = size,
            crc = crc.value,
            checksums = rawChecksums,
        )
        return true
    }

    private fun trackedEntry(prefix: String, referenced: MutableSet<String>): (String) -> String? =
        { source -> copySource(source, prefix, referenced) }

    private fun trackedLookup(referenced: MutableSet<String>): (String) -> String? =
        { source -> sourceToArchiveEntry[mediaSourceKey(source)]?.also { referenced.add(it) } }

    private fun openImageStream(imgUri: String): java.io.InputStream? {
        val uri = Uri.parse(imgUri)
        // Handle content:// and file:// URIs
        if (uri.scheme == "content" || uri.scheme == "file") {
            return try { context.contentResolver.openInputStream(uri) } catch (_: Exception) { null }
        }
        // Handle bare file paths (from processImages)
        val file = java.io.File(imgUri)
        if (file.exists()) return try { file.inputStream() } catch (_: Exception) { null }
        return null
    }

    private fun mediaSourceKey(source: String): String {
        val raw = source.removePrefix("file://")
        return when {
            source.startsWith("content://") -> source
            source.startsWith("file://") || File(raw).exists() ->
                runCatching { File(raw).canonicalPath }.getOrElse { File(raw).absolutePath }
            else -> source
        }
    }

    private fun archiveMediaEntry(prefix: String, source: String): String {
        val extension = runCatching {
            val withoutQuery = source.substringBefore('?').substringBefore('#')
            withoutQuery.substringAfterLast('.', "")
                .lowercase()
                .takeIf { it.length in 1..10 && it.all(Char::isLetterOrDigit) }
        }.getOrNull()
        return buildString {
            append(prefix)
            append(UUID.randomUUID())
            if (extension != null) {
                append('.')
                append(extension)
            }
        }
    }

    /**
     * Messages without any of these keys reference no media, so the media pass can skip decoding
     * them. Tool image metadata sits inside the escaped toolCallJson string, hence the bare name.
     */
    private fun mayReferenceMedia(rawMessage: String): Boolean =
        rawMessage.contains("\"images\":") ||
            rawMessage.contains("\"attachmentMeta\":") ||
            rawMessage.contains("toolImages")

    /** Everything else goes into the archive as it is in the spool. */
    private fun needsRewriting(rawMessage: String): Boolean =
        rawMessage.contains("\"toolCallJson\":") || mayReferenceMedia(rawMessage)

    private companion object {
        const val SNAPSHOT_CONVERSATION = "C"
        const val SNAPSHOT_RUN = "R"
        const val SNAPSHOT_MESSAGE = "M"
        const val SNAPSHOT_LOOP = "L"
        /** From here on the blocks of a conversation are deflated on several cores. */
        const val LONG_CONVERSATION_BYTES = 4L * 1024 * 1024
        const val MEDIA_BUFFER_BYTES = 256 * 1024
        const val MEDIA_IN_MEMORY_BYTES = 8L * 1024 * 1024
    }
}
