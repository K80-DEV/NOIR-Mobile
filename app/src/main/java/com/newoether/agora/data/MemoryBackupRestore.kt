package com.newoether.agora.data

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream

private const val ACTIVE = "memories/active_memory.md"
private const val MEMORIES = "memories/memory_db/"
private const val SKILLS = "memories/skill_db/"
private const val MEMORY_DESCRIPTIONS = MEMORIES + "memory_meta.json"
private const val SKILL_DESCRIPTIONS = SKILLS + "skill_meta.json"

/** When each memory and skill was last changed, by its name in a backup. */
internal fun memoryTimes(memory: MemoryManager, skills: SkillManager): Map<String, Long> = buildMap {
    if (memory.getActiveMemory().isNotEmpty()) put(ACTIVE, memory.changedAt(null))
    memory.listFiles().forEach { put(MEMORIES + it.name, memory.changedAt(it.name)) }
    skills.listFiles().forEach { put(SKILLS + it.name, skills.changedAt(it.name)) }
}

/** Writes all memories and skills into a backup, each with its description and the time of its last change. */
internal fun writeMemories(zip: ZipArchiveOutputStream, memory: MemoryManager, skills: SkillManager) {
    fun add(name: String, text: String) {
        zip.putArchiveEntry(ZipArchiveEntry(name))
        zip.write(text.toByteArray())
        zip.closeArchiveEntry()
    }
    memory.getActiveMemory().takeIf { it.isNotEmpty() }?.let { add(ACTIVE, it) }
    memory.listFiles().forEach { add(MEMORIES + it.name, memory.readFile(it.name)) }
    memory.getMetaJson().takeIf { it != "{}" }?.let { add(MEMORY_DESCRIPTIONS, it) }
    skills.listFiles().forEach { add(SKILLS + it.name, skills.readFile(it.name)) }
    skills.getMetaJson().takeIf { it != "{}" }?.let { add(SKILL_DESCRIPTIONS, it) }
    add(NativeBackupFormat.MEMORY_TIMES_ENTRY, Json.encodeToString(memoryTimes(memory, skills)))
}

/**
 * Restores the memories and skills of a backup and returns how many were written.
 *
 * A merge adds what is missing. Of two different versions it keeps the one that was changed last. A backup without
 * times updates only what did not change here since the last import, because nothing tells which version is newer.
 */
internal class MemoryBackupRestore(
    private val memory: MemoryManager,
    private val skills: SkillManager,
    private val library: ImportedLibrary,
) {
    private class Target(
        val text: String?,
        val changedAt: Long,
        val description: String,
        val write: (String) -> Unit,
        val describe: (String) -> Unit,
        val setChangedAt: (Long) -> Unit,
    )

    /** Reads every entry before a replace deletes anything, so an unreadable backup changes nothing. */
    suspend fun restore(archive: NativeBackupArchive, replace: Boolean, beforeWrite: suspend () -> Unit): Int {
        val entries = archive.names().filter { it.startsWith("memories/") }
            .mapNotNull { path -> archive.bytes(path)?.let { path to it.decodeToString() } }.toMap()
        val times = archive.bytes(NativeBackupFormat.MEMORY_TIMES_ENTRY)
            ?.let { bytes -> runCatching { Json.decodeFromString<Map<String, Long>>(bytes.decodeToString()) }.getOrNull() }
            .orEmpty()
        val descriptions = mapOf(MEMORIES to MEMORY_DESCRIPTIONS, SKILLS to SKILL_DESCRIPTIONS)
            .mapValues { (_, path) -> entries[path]?.let { Json.decodeFromString<Map<String, String>>(it) }.orEmpty() }
        beforeWrite()
        if (replace) {
            memory.listFiles().forEach { memory.deleteFile(it.name) }
            skills.listFiles().forEach { skills.deleteFile(it.name) }
            if (memory.getActiveMemory().isNotEmpty()) memory.updateActiveMemory("", "replace")
        }
        val known = library.read()
        val restored = mutableMapOf<String, ImportedLibrary.Known>()
        var written = 0
        for ((path, text) in entries) {
            val target = target(path) ?: continue
            if (path == ACTIVE && text.isBlank()) continue
            val description = descriptions.entries.firstOrNull { path.startsWith(it.key) }
                ?.let { it.value[path.removePrefix(it.key)] }.orEmpty()
            val at = times[path]?.takeIf { it > 0L }
            val newer = when {
                target.text == null -> true
                target.text == text -> false
                at != null -> at > target.changedAt
                else -> known[path]?.sha == ImportedLibrary.sha(target.text)
            }
            if (newer) {
                target.write(text)
                written++
            }
            if (newer && description.isNotBlank() || target.description.isBlank() && description.isNotBlank()) {
                target.describe(description)
            }
            if (newer && at != null) target.setChangedAt(at)
            if (newer || target.text == text) restored[path] = ImportedLibrary.Known(ImportedLibrary.sha(text))
        }
        library.add(restored)
        return written
    }

    private fun target(path: String): Target? = when {
        path == MEMORY_DESCRIPTIONS || path == SKILL_DESCRIPTIONS -> null
        path == ACTIVE -> Target(
            memory.getActiveMemory().ifEmpty { null }, memory.changedAt(null), "",
            { memory.updateActiveMemory(it, "replace") }, {}, { memory.setChangedAt(null, it) },
        )
        path.startsWith(MEMORIES) -> {
            val name = path.removePrefix(MEMORIES)
            val here = memory.changedAt(name) > 0L
            Target(
                if (here) memory.readFile(name) else null, memory.changedAt(name), memory.getDescription(name),
                { if (here) memory.editFile(name, it) else memory.createFile(name, it) },
                { memory.setDescription(name, it) }, { memory.setChangedAt(name, it) },
            )
        }
        path.startsWith(SKILLS) -> {
            val name = path.removePrefix(SKILLS)
            val here = skills.changedAt(name) > 0L
            Target(
                if (here) skills.readFile(name) else null, skills.changedAt(name), skills.getDescription(name),
                { if (here) skills.editFile(name, it) else skills.createFile(name, it) },
                { skills.editFile(name, description = it) }, { skills.setChangedAt(name, it) },
            )
        }
        else -> null
    }
}
