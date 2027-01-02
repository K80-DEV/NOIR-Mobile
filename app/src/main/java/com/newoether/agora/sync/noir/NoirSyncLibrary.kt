package com.newoether.agora.sync.noir

import com.newoether.agora.data.BuiltInPrompts
import com.newoether.agora.data.MemoryManager
import com.newoether.agora.data.PredefinedVariables
import com.newoether.agora.data.PromptItemType
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.data.SkillManager
import com.newoether.agora.data.SystemPromptEntry
import kotlinx.coroutines.flow.first
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest

@Serializable
internal data class NoirLibraryEntry(val label: String, val text: String)

@Serializable
internal data class NoirLibrarySnapshot(
    val revision: String,
    val entries: Map<String, NoirLibraryEntry>,
    /** False for a server from before skills were synced. */
    val skills: Boolean = false,
    /** False for a server from before the face was synced. */
    val face: Boolean = false,
    /** False for a server from before the settings of the harness were synced. */
    val harness: Boolean = false,
    /** How long a skill can be on this server. One from before 0.9.4.8.6 does not say it. */
    @SerialName("skill_bytes") val skillBytes: Int = 64 * 1024,
)

@Serializable
internal data class NoirLibraryPatch(val base: String, val changes: Map<String, NoirLibraryEntry?>)

internal class NoirSyncLibrary(
    private val memory: MemoryManager,
    private val settings: SettingsManager,
    private val skills: SkillManager,
    private val harness: NoirHarnessStore = NoirHarnessSettings(settings),
    private val syncs: (NoirSyncPart) -> Boolean = { true },
) {
    /** [keep] is the user's choice for the items that changed on both sides. */
    suspend fun sync(
        api: NoirSyncApi,
        base: Map<String, String>,
        keep: NoirKeep? = null,
        save: (Map<String, String>) -> Unit,
    ): Int {
        val prompts = settings.systemPrompts.first()
        val remote = api.library()
        val local = snapshot(prompts, remote)
        val phoneOnly = if (remote.skills) skillsOnlyHere(remote.skillBytes) else emptySet()
        val download = mutableMapOf<String, NoirLibraryEntry?>()
        val upload = mutableMapOf<String, NoirLibraryEntry?>()
        val settled = mutableMapOf<String, String>()
        val conflicts = mutableListOf<String>()
        for (key in base.keys + local.keys + remote.entries.keys) {
            val here = local[key]
            val there = remote.entries[key]
            val before = base[key]
            if (!syncs(part(key))) {
                if (before != null) settled[key] = before
                continue
            }
            // An older server says nothing about skills, and one that is too long for NOIR is not gone.
            if (key.startsWith(skillPrefix) && (!remote.skills || key in phoneOnly)) {
                if (before != null) settled[key] = before
                continue
            }
            if (key == faceKey && !remote.face || key.startsWith(harnessPrefix) && !remote.harness) {
                if (before != null) settled[key] = before
                continue
            }
            val protectedPrompt = key.startsWith(promptPrefix) && here == null &&
                prompts.any { it.id == key.removePrefix(promptPrefix) }
            val after = when {
                protectedPrompt -> {
                    // NOIR cannot show a prompt that is made of several parts, so the phone's one is never sent.
                    val kept = there?.let { PHONE_ONLY + it.fingerprint() } ?: continue
                    if (keep == NoirKeep.NOIR) {
                        download[key] = there
                        there
                    } else {
                        if (keep == NoirKeep.PHONE || before == kept) settled[key] = kept
                        else conflicts += name(key, there)
                        continue
                    }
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
                // Nobody wants to be asked about a face or a switch. The one on the phone wins. Rules are something the user wrote.
                keep == NoirKeep.PHONE || keep == null && (key == faceKey || key.startsWith(harnessPrefix) && key != rulesKey) -> {
                    upload[key] = here
                    here
                }
                keep == NoirKeep.NOIR -> {
                    download[key] = there
                    there
                }
                else -> {
                    conflicts += name(key, here ?: there)
                    if (before != null) settled[key] = before
                    continue
                }
            }
            if (after != null) settled[key] = after.fingerprint()
        }
        if (upload.isNotEmpty()) api.patchLibrary(NoirLibraryPatch(remote.revision, upload), remote.skills, remote.face, remote.harness)
        if (download.isNotEmpty()) apply(local, download, remote)
        save(settled)
        if (conflicts.isNotEmpty()) throw NoirReviewException(
            emptySet(), "${conflicts.size} account item(s) need review. Both versions of those items were kept.", conflicts,
        )
        return download.size + upload.size
    }

    private fun part(key: String) = when {
        key == faceKey -> NoirSyncPart.FACE
        key == developerKey -> NoirSyncPart.DEVELOPER
        key.startsWith(harnessPrefix) -> NoirSyncPart.HARNESS
        key.startsWith(memoryPrefix) -> NoirSyncPart.MEMORIES
        key.startsWith(skillPrefix) -> NoirSyncPart.SKILLS
        key.startsWith(promptPrefix) -> NoirSyncPart.PROMPTS
        else -> NoirSyncPart.SETTINGS
    }

    private fun name(key: String, entry: NoirLibraryEntry?): String =
        if (key.startsWith(memoryPrefix) || key.startsWith(skillPrefix)) key.substringAfter(':') else entry?.label.orEmpty().ifBlank { if (key == rulesKey) "Harness" else "Compact" }

    private fun skillsOnlyHere(most: Int): Set<String> = synchronized(skills) {
        skills.listFiles().filterNot { it.name.isPortableSkill(most) }.mapTo(mutableSetOf()) { skillPrefix + it.name }
    }

    private fun String.isPortableSkill(most: Int) = isPortableMemoryName() && this != "skills.json.md" &&
        skills.readFile(this).encodeToByteArray().size <= most && skills.getDescription(this).length <= DESCRIPTION_CHARS

    private suspend fun snapshot(prompts: List<SystemPromptEntry>, remote: NoirLibrarySnapshot): Map<String, NoirLibraryEntry> = buildMap {
        val compactionPrompt = settings.contextCompactPrompt.first()
        if (compactionPrompt.isNotBlank() && compactionPrompt != BuiltInPrompts.CONTEXT_COMPACT_SYSTEM) {
            put(compactionKey, NoirLibraryEntry("", compactionPrompt))
        }
        if (remote.face) settings.foldables.settings.first().faceText()?.let { put(faceKey, NoirLibraryEntry("", it)) }
        if (remote.harness) harness.read().entries().forEach { (name, text) -> put(harnessPrefix + name, NoirLibraryEntry("", text)) }
        synchronized(memory) {
            memory.listFiles().filter { it.name.isPortableMemoryName() }.forEach { file ->
                put(memoryPrefix + file.name, NoirLibraryEntry(file.description, memory.readFile(file.name)))
            }
        }
        if (remote.skills) synchronized(skills) {
            skills.listFiles().filter { it.name.isPortableSkill(remote.skillBytes) }.forEach { file ->
                put(skillPrefix + file.name, NoirLibraryEntry(file.description, skills.readFile(file.name)))
            }
        }
        prompts.forEach { prompt ->
            val text = prompt.portableText()
            if (text != null) put(promptPrefix + prompt.id, NoirLibraryEntry(prompt.title, text))
        }
    }

    private suspend fun apply(before: Map<String, NoirLibraryEntry>, changes: Map<String, NoirLibraryEntry?>, remote: NoirLibrarySnapshot) {
        val prompts = settings.systemPrompts.first()
        check(snapshot(prompts, remote) == before) { "Android account data changed during sync. Retry to reconcile it." }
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
        synchronized(skills) {
            changes.filterKeys { it.startsWith(skillPrefix) }.forEach { (key, value) ->
                val name = key.removePrefix(skillPrefix)
                check(name.isPortableMemoryName()) { "NOIR returned an unsupported skill name." }
                when {
                    value == null -> skills.deleteFile(name)
                    key in before -> skills.editFile(name, content = value.text, description = value.label)
                    else -> skills.createFile(name, value.text, value.label)
                }
            }
        }
        if (compactionKey in changes) {
            settings.saveContextCompactPrompt(changes[compactionKey]?.text.orEmpty())
        }
        if (faceKey in changes) settings.foldables.change { it.withFace(changes[faceKey]?.text) }
        val works = changes.filterKeys { it.startsWith(harnessPrefix) }
        if (works.isNotEmpty()) harness.change { works.entries.fold(it) { all, (key, value) -> all.with(key.removePrefix(harnessPrefix), value?.text) } }
        val promptChanges = changes.filterKeys { it.startsWith(promptPrefix) }
        if (promptChanges.isNotEmpty()) {
            val updated = prompts.mapNotNull { prompt ->
                val key = promptPrefix + prompt.id
                if (key !in promptChanges) prompt else promptChanges[key]?.let {
                    // The user chose NOIR's plain text over a prompt of several parts.
                    if (key !in before) return@let SystemPromptEntry(id = prompt.id, title = it.label, content = it.text)
                    prompt.copy(
                        title = it.label, content = it.text,
                        systemItems = prompt.systemItems.map { item -> item.copy(value = it.text) },
                    )
                }
            }.toMutableList()
            promptChanges.filterKeys { key -> key !in before && prompts.none { promptPrefix + it.id == key } }.forEach { (key, value) ->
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
        const val PHONE_ONLY = "phone:"
        const val DESCRIPTION_CHARS = 512
        const val memoryPrefix = "memory:"
        const val skillPrefix = "skill:"
        const val promptPrefix = "prompt:"
        const val faceKey = "setting:face"
        const val harnessPrefix = "setting:harness."
        const val rulesKey = "setting:harness.rules"
        const val developerKey = "setting:harness.dev"
        const val compactionKey = "setting:compaction_prompt"
    }
}
