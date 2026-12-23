package com.newoether.agora.sync.noir

import android.content.Context
import android.net.Uri
import com.newoether.agora.data.DataExporter
import com.newoether.agora.data.DataImporter
import com.newoether.agora.data.MemoryManager
import com.newoether.agora.data.NativeBackupArchive
import com.newoether.agora.data.NativeBackupFormat
import com.newoether.agora.data.NativeConversationGraphImporter
import com.newoether.agora.data.NativeConversationGraphSource
import com.newoether.agora.data.NativeConversationMediaRestorer
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.data.SkillManager
import com.newoether.agora.data.local.semanticModelSnapshot
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.data.repository.ConversationSettingsTransferCoordinator
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal class NoirArchiveHistory(
    private val context: Context,
    private val repository: ConversationRepository,
    private val settings: SettingsManager,
    memory: MemoryManager,
    skills: SkillManager,
    private val transfers: ConversationSettingsTransferCoordinator,
) {
    private val exporter = DataExporter(context, settings, memory, skills)
    private val json = Json { ignoreUnknownKeys = true }
    private val db = checkNotNull(repository.database)
    private val restorer = NativeConversationMediaRestorer(context, json)
    private val importer = NativeConversationGraphImporter(db, repository.chatDao, json, restorer)

    suspend fun marker(id: String): Long? {
        check(repository.chatDao.getLiveRun(id) == null) { "Wait for the Android response to finish before syncing." }
        return repository.getConversation(id)?.dataChangedAt
    }

    /** Changes with everything worth syncing. Unlike [marker], it ignores an unsent draft. */
    suspend fun change(id: String): Long? = marker(id)?.let { repository.chatDao.sharedClock(id)?.sharedAt ?: it }

    fun temp(): File = File.createTempFile("noir-chat-", ".zip", context.cacheDir)

    /** With [partial], unavailable media is left out. Such an archive must never be sent to NOIR. */
    suspend fun export(local: String, wire: String, target: File, expected: Long, partial: Boolean = false) {
        val raw = if (local == wire) target else temp()
        try {
            val result = exporter.export(
                Uri.fromFile(raw), setOf(DataExporter.ExportCategory.CONVERSATIONS),
                includeApiKeys = false, onlyConversation = local,
            )
            check(partial || result.missingResourceCount == 0) { "Some chat media is unavailable on Android. The server copy was kept." }
            check(marker(local) == expected) { "The chat changed while it was being prepared." }
            if (local != wire) rekey(raw, target, local, wire)
        } finally {
            if (raw != target) raw.delete()
        }
    }

    suspend fun restore(wire: String, local: String, input: File, expected: Long?) {
        val converted = if (wire == local) input else temp()
        try {
            if (wire != local) rekey(input, converted, wire, local)
            transfers.completePendingImport()
            NativeBackupArchive.open(converted).use { archive ->
                val manifest = json.parseToJsonElement(
                    checkNotNull(archive[NativeBackupFormat.MANIFEST_ENTRY]).decodeToString(),
                ).jsonObject
                val version = manifest.getValue("agora_export_version").jsonPrimitive.int
                check(NativeBackupFormat.isSupported(version)) { "NOIR sent an unsupported conversation format." }
                val media = restorer.restoreConversationMedia(archive)
                var committed = false
                try {
                    NativeConversationGraphSource.open(archive, version, context.cacheDir).use { graph ->
                        val strategy = DataImporter.ImportStrategy.MERGE
                        val headers = graph.open(NativeConversationGraphSource.Part.HEADERS).use {
                            importer.readConversationGraphHeaders(it, strategy, media) { it }
                        }
                        val semantic = semanticModelSnapshot(
                            settings.activeEmbeddingModelId.first(), settings.embeddingModels.first().map { it.id },
                        )
                        val transfer = importer.importConversationGraph(
                            graph, strategy, headers, media, version, semantic,
                            syncTarget = local to expected,
                        )
                        committed = true
                        transfers.completeImport(transfer)
                    }
                } finally {
                    if (!committed) media.createdFiles.forEach { it.delete() }
                }
            }
        } finally {
            if (input != converted) converted.delete()
        }
    }

    private fun rekey(file: File, target: File, from: String, to: String) {
        val oldEntry = NativeBackupFormat.conversationEntry(from)
        val newEntry = NativeBackupFormat.conversationEntry(to)
        ZipFile(file).use { source ->
            ZipOutputStream(target.outputStream().buffered()).use { output ->
                for (entry in source.entries().asSequence()) {
                    if (entry.name == NativeBackupFormat.RAW_CHECKSUMS_ENTRY) continue
                    output.putNextEntry(ZipEntry(if (entry.name == oldEntry) newEntry else entry.name))
                    source.getInputStream(entry).use { input ->
                        when (entry.name) {
                            oldEntry, NativeBackupFormat.CONVERSATIONS_ENTRY, NativeBackupFormat.CONVERSATION_INDEX_ENTRY -> {
                                val tree = json.parseToJsonElement(input.bufferedReader().readText()).jsonObject
                                val lists = tree.mapValues { (key, value) ->
                                    if (key !in setOf("conversations", "messages", "runs", "loops")) value else
                                        JsonArray(value.jsonArray.map { row ->
                                            JsonObject(row.jsonObject.mapValues { (name, field) ->
                                                when {
                                                    key == "conversations" && name == "id" && field == JsonPrimitive(from) -> JsonPrimitive(to)
                                                    name == "conversationId" && field == JsonPrimitive(from) -> JsonPrimitive(to)
                                                    name == "entry" && field == JsonPrimitive(oldEntry) -> JsonPrimitive(newEntry)
                                                    else -> field
                                                }
                                            })
                                        })
                                }
                                output.write(JsonObject(lists).toString().encodeToByteArray())
                            }
                            else -> input.copyTo(output)
                        }
                    }
                    output.closeEntry()
                }
            }
        }
    }
}
