package com.newoether.agora.data

import com.newoether.agora.model.AttachmentItem
import com.newoether.agora.model.AttachmentMeta
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.decodeFromStream
import java.io.File
import java.io.InputStream
import java.util.Base64
import java.util.UUID

/** Reads the settings export of Kai 9000 (kai-settings.json). Keys, passwords and accounts in it are never read. */
class KaiChatImporter {

    /** Only these parts are kept in memory. The rest of the file, keys included, is skipped while reading. */
    @Serializable
    private data class RawExport(
        val version: Int? = null,
        @SerialName("soul_text") val soul: String = "",
        @SerialName("agent_memories") val memories: List<JsonElement> = emptyList(),
        val conversations: List<JsonElement> = emptyList(),
    )

    @Serializable
    data class KaiMemory(val key: String = "", val content: String = "")

    @Serializable
    data class KaiFile(val data: String = "", val mimeType: String = "", val fileName: String? = null)

    @Serializable
    data class KaiMessage(
        val id: String,
        val role: String,
        val content: String = "",
        val attachments: List<KaiFile> = emptyList(),
        val isThinking: Boolean = false,
        val reasoningContent: String? = null,
        val mimeType: String? = null,
        val data: String? = null,
        val fileName: String? = null,
        /** Not in an export of Kai. Other formats know when a message was written. */
        val time: Long? = null,
    ) {
        /** Older chats keep one file on the message itself. */
        val files get() = attachments.ifEmpty { listOfNotNull(data?.let { KaiFile(it, mimeType.orEmpty(), fileName) }) }
    }

    @Serializable
    data class KaiConversation(
        val id: String,
        val messages: List<KaiMessage> = emptyList(),
        val createdAt: Long,
        val updatedAt: Long = createdAt,
        val title: String = "",
    ) {
        val name get() = title.split(Regex("\\s+")).filter(String::isNotEmpty).joinToString(" ").ifEmpty { "Kai chat" }
        val shown get() = messages.count { it.visible }
    }

    /** The newest message of a chat that is already here. */
    data class Tail(val id: String, val timestamp: Long)

    data class KaiExport(val conversations: List<KaiConversation>, val memories: List<KaiMemory>, val soul: String)

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    @OptIn(ExperimentalSerializationApi::class)
    fun parse(input: InputStream): KaiExport? {
        val raw = runCatching { json.decodeFromStream<RawExport>(input) }.getOrElse { if (it is Exception) return null else throw it }
        // As in Kai itself, one damaged entry does not stop the others.
        val chats = raw.conversations.mapNotNull { it.read<KaiConversation>() }.filter { it.id.isNotBlank() && it.shown > 0 }
        val memories = raw.memories.mapNotNull { it.read<KaiMemory>() }.filter { it.content.isNotBlank() }
        return KaiExport(chats, memories, raw.soul.trim())
            .takeIf { raw.version != null && (chats.isNotEmpty() || memories.isNotEmpty() || it.soul.isNotEmpty()) }
    }

    private inline fun <reified T> JsonElement.read(): T? =
        (this as? JsonObject)?.let { runCatching { json.decodeFromJsonElement<T>(it) }.getOrNull() }

    /**
     * Kai keeps no time per message, so they get the time of the chat in their order. Files go below [filesDir];
     * messages in [existing] are already here, so theirs are not written again. [tails] has the chats that are here:
     * Kai drops the oldest messages of a long chat, so a newer export may no longer start where the last one ended.
     */
    fun toImportFormat(
        conversations: List<KaiConversation>,
        filesDir: File,
        existing: Set<String> = emptySet(),
        tails: Map<String, Tail> = emptyMap(),
        written: MutableList<File> = mutableListOf(),
    ): ClaudeChatImporter.ImportConversations {
        val chats = mutableListOf<ClaudeChatImporter.ImportChatEntity>()
        val messages = mutableListOf<ClaudeChatImporter.ImportMessageEntity>()
        for (chat in conversations) {
            chats += ClaudeChatImporter.ImportChatEntity(chat.id, chat.name, maxOf(chat.updatedAt, chat.createdAt))
            val tail = tails[chat.id]
            var parent: String? = tail?.id
            var time = maxOf(chat.createdAt, (tail?.timestamp ?: 0L) + 1)
            val thoughts = linkedSetOf<String>()
            for (message in chat.messages) {
                if (message.role == "user") thoughts.clear()
                if (message.role == "assistant") {
                    message.reasoningContent?.takeIf(String::isNotBlank)?.let(thoughts::add)
                    // What the model said before it used a tool: part of the reasoning of the answer that follows.
                    if (message.isThinking && message.content.isNotBlank()) thoughts += message.content
                }
                if (!message.visible) continue
                val images = mutableListOf<String>()
                val items = if (message.id in existing) emptyList() else message.files.map { it.save(filesDir, images, written) }
                time = maxOf(time, message.time ?: 0L)
                messages += ClaudeChatImporter.ImportMessageEntity(
                    id = message.id,
                    conversationId = chat.id,
                    parentId = parent,
                    text = message.content,
                    images = images,
                    thoughts = thoughts.joinToString("\n\n").ifEmpty { null },
                    participant = if (message.role == "user") "USER" else "MODEL",
                    timestamp = time++,
                    attachmentMeta = items.takeIf { it.isNotEmpty() }
                        ?.let { Json.encodeToString(AttachmentMeta.serializer(), AttachmentMeta(it)) },
                )
                thoughts.clear()
                parent = message.id
            }
        }
        return ClaudeChatImporter.ImportConversations(chats, messages)
    }

    private fun KaiFile.save(filesDir: File, images: MutableList<String>, written: MutableList<File>): AttachmentItem {
        val mime = mimeType.substringBefore(';').trim().lowercase()
        val bytes = runCatching { Base64.getMimeDecoder().decode(data) }.getOrNull()?.takeIf { it.isNotEmpty() }
        val picture = bytes?.let(::pictureType)
        val name = fileName?.substringAfterLast('/')?.substringAfterLast('\\')?.takeIf(String::isNotBlank)
        val type = if (picture != null || bytes == null && mime.startsWith("image/")) "image" else "file"
        if (bytes == null) return AttachmentItem(type = type, fileName = name, mimeType = mime, unavailable = true)
        val extension = picture ?: name?.substringAfterLast('.', "")?.lowercase()
            ?.takeIf { it.length in 1..10 && it.all(Char::isLetterOrDigit) }
            ?: if (mime == "application/pdf") "pdf" else if (mime.startsWith("text/")) "txt" else "bin"
        val directory = if (picture != null) File(filesDir, "images").apply { mkdirs() } else filesDir
        val target = File(directory, "${if (picture != null) "img" else "att"}_import_${UUID.randomUUID()}.$extension")
        written += target
        target.writeBytes(bytes)
        if (picture != null) images += target.absolutePath
        return AttachmentItem(
            originalUri = "file://${target.absolutePath}",
            type = type,
            fileName = name ?: "file.$extension",
            mimeType = if (picture != null) "image/${if (picture == "jpg") "jpeg" else picture}" else mime.ifEmpty { null },
            imageIndex = images.lastIndex.takeIf { picture != null },
            fileSize = bytes.size.toLong(),
            textContent = if (picture == null) bytes.text() else null,
        )
    }

    /** The text of a text file, or null when the bytes are something else. */
    private fun ByteArray.text(): String? = takeIf { it.size <= MAX_TEXT && 0.toByte() !in it }
        ?.let { runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(it)).toString() }.getOrNull() }

    /** By content and not by the name the file claims to have. */
    private fun pictureType(bytes: ByteArray): String? {
        fun at(offset: Int, text: String) = bytes.size >= offset + text.length &&
            text.indices.all { bytes[offset + it] == text[it].code.toByte() }
        return when {
            at(0, "\u00ff\u00d8\u00ff") -> "jpg"
            at(0, "\u0089PNG") -> "png"
            at(0, "GIF8") -> "gif"
            at(0, "RIFF") && at(8, "WEBP") -> "webp"
            else -> null
        }
    }

    companion object {
        private const val MAX_TEXT = 1024 * 1024

        private val KaiMessage.visible
            get() = when (role) {
                "user" -> content.isNotBlank() || files.isNotEmpty()
                "assistant" -> !isThinking && (content.isNotBlank() || files.isNotEmpty())
                else -> false
            }

        fun memoryText(memories: List<KaiMemory>, source: String = "Kai"): String = memories.joinToString("\n\n", "# Memories from $source\n\n", "\n") {
            "## ${it.key.replace(Regex("\\s+"), " ").trim().ifEmpty { "Note" }}\n\n${it.content.trim()}"
        }
    }
}
