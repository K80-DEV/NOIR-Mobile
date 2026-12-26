package com.newoether.agora.data

import java.io.InputStream
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.decodeFromStream

/**
 * Reads the portable export of Kate (Alexandria) into the form that the Kai import already knows. Past tasks are only
 * a note: nothing in the file ever becomes a task that runs.
 */
class KateChatImporter {
    @Serializable
    private data class RawExport(
        val format: String = "",
        @SerialName("schema_version") val version: Int = 0,
        val conversations: List<JsonElement> = emptyList(),
        @SerialName("memory_notes") val notes: List<JsonElement> = emptyList(),
        @SerialName("historical_tasks") val tasks: List<JsonElement> = emptyList(),
    )

    @Serializable
    private data class Conversation(
        val id: String,
        val title: String = "",
        @SerialName("created_at") val created: String = "",
        @SerialName("updated_at") val updated: String = "",
        val messages: List<JsonElement> = emptyList(),
    )

    @Serializable
    private data class Message(
        val id: String,
        val role: String,
        val sequence: Double? = null,
        @SerialName("created_at") val created: String = "",
        val text: String = "",
        val attachments: List<Attachment> = emptyList(),
    )

    /** The format names files that it does not contain. */
    @Serializable
    private data class Attachment(
        @SerialName("media_type") val type: String = "",
        @SerialName("display_name") val name: String? = null,
        val data: String = "",
    )

    @Serializable
    private data class Note(val text: String = "")

    @Serializable
    private data class Task(
        val title: String = "",
        val state: String = "",
        @SerialName("created_at") val created: String = "",
        @SerialName("updated_at") val updated: String = "",
    )

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    /** Null when this is something else, or a version of the format that is not known here. */
    @OptIn(ExperimentalSerializationApi::class)
    fun parse(input: InputStream): KaiChatImporter.KaiExport? {
        val raw = runCatching { json.decodeFromStream<RawExport>(input) }.getOrElse { if (it is Exception) return null else throw it }
        if (raw.format != FORMAT || raw.version != VERSION) return null
        val chats = raw.conversations.mapNotNull { it.read<Conversation>() }.filter { it.id.isNotBlank() }.map(::chat).filter { it.shown > 0 }
        val notes = raw.notes.mapNotNull { it.read<Note>()?.text }.filter(String::isNotBlank).map { KaiChatImporter.KaiMemory("Note", it) }
        val past = raw.tasks.mapNotNull { it.read<Task>() }.filter { it.title.isNotBlank() }.joinToString("\n") {
            "- ${it.title.oneLine()} (${it.state.oneLine().ifEmpty { "?" }}, ${it.updated.ifEmpty { it.created }.take(DAY).ifEmpty { "?" }})"
        }
        val memories = if (past.isEmpty()) notes else notes + KaiChatImporter.KaiMemory("Past tasks", "$PAST\n\n$past")
        return KaiChatImporter.KaiExport(chats, memories, "").takeIf { chats.isNotEmpty() || memories.isNotEmpty() }
    }

    private fun chat(chat: Conversation): KaiChatImporter.KaiConversation {
        val messages = chat.messages.mapNotNull { it.read<Message>() }.filter { it.id.isNotBlank() }
            .sortedBy { it.sequence ?: Double.MAX_VALUE }.map {
                KaiChatImporter.KaiMessage(
                    id = id("message", chat.id, it.id), role = it.role, content = it.text, time = time(it.created),
                    attachments = it.attachments.map { file -> KaiChatImporter.KaiFile(file.data, file.type, file.name) },
                )
            }
        val created = time(chat.created) ?: messages.firstNotNullOfOrNull { it.time } ?: System.currentTimeMillis()
        return KaiChatImporter.KaiConversation(id("chat", chat.id), messages, created, time(chat.updated) ?: created, chat.title)
    }

    /** The IDs in the file only have to be unique in it. These are always the same for the same chat. */
    private fun id(vararg parts: String) = UUID.nameUUIDFromBytes(("kate\n" + parts.joinToString("\n")).toByteArray()).toString()

    private fun time(text: String): Long? = runCatching { OffsetDateTime.parse(text).toInstant() }
        .recoverCatching { Instant.parse(text) }.getOrNull()?.toEpochMilli()?.takeIf { it > 0 }

    private fun String.oneLine() = replace(Regex("\\s+"), " ").trim().take(LINE)

    private inline fun <reified T> JsonElement.read(): T? =
        (this as? JsonObject)?.let { runCatching { json.decodeFromJsonElement<T>(it) }.getOrNull() }

    private companion object {
        const val FORMAT = "assistant-portable-export"
        const val VERSION = 1
        const val PAST = "From the history of the other app. Nothing here is still to be done."
        const val DAY = 10
        const val LINE = 300
    }
}
