package com.newoether.agora.sync.noir

import com.newoether.agora.data.BuiltInPrompts
import com.newoether.agora.data.MemoryManager
import com.newoether.agora.data.PredefinedVariables
import com.newoether.agora.data.PromptItemType
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.data.SystemPromptEntry
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest

@Serializable
internal data class NoirLibraryEntry(val label: String, val text: String)

@Serializable
internal data class NoirLibrarySnapshot(val revision: String, val entries: Map<String, NoirLibraryEntry>)

@Serializable
internal data class NoirLibraryPatch(val base: String, val changes: Map<String, NoirLibraryEntry?>)

internal class NoirSyncLibrary(
    private val memory: MemoryManager,
    private val settings: SettingsManager,
) {
    suspend fun sync(api: NoirSyncApi, base: Map<String, String>, save: (Map<String, String>) -> Unit): Int {
        val prompts = settings.systemPrompts.first()
        val local = snapshot(prompts)
        val remote = api.library()
        val download = mutableMapOf<String, NoirLibraryEntry?>()
        val upload = mutableMapOf<String, NoirLibraryEntry?>()
        val settled = mutableMapOf<String, String>()
        var conflicts = 0
        for (key in base.keys + local.keys + remote.entries.keys) {
            val here = local[key]
            val there = remote.entries[key]
            val before = base[key]
            val protectedPrompt = key.startsWith(promptPrefix) && here == null &&
                prompts.any { it.id == key.removePrefix(promptPrefix) }
            val after = when {
                protectedPrompt -> {
                    if (there != null) conflicts++
                    continue
                }
                here == there -> here
                here?.fingerprint() == before -> {
                    download[key] = there
                    there
                }
                there?.fingerprint() == before -> {
                    upload[key] = here
                    here
                }
                else -> {
                    conflicts++
                    if (before != null) settled[key] = before
                    continue
                }
            }
            if (after != null) settled[key] = after.fingerprint()
        }
        if (upload.isNotEmpty()) api.patchLibrary(NoirLibraryPatch(remote.revision, upload))
        if (download.isNotEmpty()) apply(local, download)
        save(settled)
        check(conflicts == 0) { "$conflicts account item(s) need review. Both versions of those items were kept." }
        return download.size + upload.size
    }

    private suspend fun snapshot(prompts: List<SystemPromptEntry>): Map<String, NoirLibraryEntry> = buildMap {
        val compactionPrompt = settings.contextCompactPrompt.first()
        if (compactionPrompt.isNotBlank() && compactionPrompt != BuiltInPrompts.CONTEXT_COMPACT_SYSTEM) {
            put(compactionKey, NoirLibraryEntry("", compactionPrompt))
        }
        synchronized(memory) {
            memory.listFiles().filter { it.name.isPortableMemoryName() }.forEach { file ->
                put(memoryPrefix + file.name, NoirLibraryEntry(file.description, memory.readFile(file.name)))
            }
        }
        prompts.forEach { prompt ->
            val text = prompt.portableText()
            if (text != null) put(promptPrefix + prompt.id, NoirLibraryEntry(prompt.title, text))
        }
    }

    private suspend fun apply(before: Map<String, NoirLibraryEntry>, changes: Map<String, NoirLibraryEntry?>) {
        val prompts = settings.systemPrompts.first()
        check(snapshot(prompts) == before) { "Android account data changed during sync. Retry to reconcile it." }
        synchronized(memory) {
            changes.filterKeys { it.startsWith(memoryPrefix) }.forEach { (key, value) ->
                val name = key.removePrefix(memoryPrefix)
                check(name.isPortableMemoryName()) { "NOIR returned an unsupported memory name." }
                when {
                    value == null -> memory.deleteFile(name)
                    key in before -> memory.editFile(name, content = value.text, description = value.label)
                    else -> memory.createFile(name, value.text, value.label)
                }
            }
        }
        if (compactionKey in changes) {
            settings.saveContextCompactPrompt(changes[compactionKey]?.text.orEmpty())
        }
        val promptChanges = changes.filterKeys { it.startsWith(promptPrefix) }
        if (promptChanges.isNotEmpty()) {
            val updated = prompts.mapNotNull { prompt ->
                val key = promptPrefix + prompt.id
                if (key !in promptChanges) prompt else promptChanges[key]?.let {
                    prompt.copy(
                        title = it.label, content = it.text,
                        systemItems = prompt.systemItems.map { item -> item.copy(value = it.text) },
                    )
                }
            }.toMutableList()
            promptChanges.filterKeys { it !in before }.forEach { (key, value) ->
                if (value != null) updated.add(SystemPromptEntry(
                    id = key.removePrefix(promptPrefix), title = value.label, content = value.text,
                ))
            }
            settings.saveSystemPrompts(updated)
        }
    }

    private fun String.isPortableMemoryName(): Boolean =
        length in 4..100 && endsWith(".md") && !startsWith(".") && this == trim() &&
            none { it == '/' || it == '\\' || it.code < 32 }

    private fun SystemPromptEntry.portableText(): String? {
        if (systemItems.size > 1 || systemItems.any { it.type != PromptItemType.CUSTOM } ||
            userItems.any { !PredefinedVariables.isPromptItem(it) } ||
            assistantItems.any { !PredefinedVariables.isPromptItem(it) } ||
            userPrependItems.isNotEmpty() || userPostpendItems.isNotEmpty()) return null
        return (systemItems.singleOrNull()?.value ?: content).takeIf { it.isNotBlank() }
    }

    private fun NoirLibraryEntry.fingerprint(): String =
        MessageDigest.getInstance("SHA-256").digest(Json.encodeToString(this).encodeToByteArray())
            .joinToString("") { "%02x".format(it) }

    private companion object {
        const val memoryPrefix = "memory:"
        const val promptPrefix = "prompt:"
        const val compactionKey = "setting:compaction_prompt"
    }
}
