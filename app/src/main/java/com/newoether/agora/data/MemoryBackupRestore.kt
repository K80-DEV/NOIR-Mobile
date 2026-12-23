package com.newoether.agora.data

/** Restores one entry of a backup's memories and skills. Returns true if it counts as a memory for the user. */
internal fun restoreMemoryFile(
    path: String,
    text: String,
    memory: MemoryManager,
    skills: SkillManager,
    replace: Boolean,
    existingMemories: Set<String>,
    existingSkills: Set<String>,
): Boolean {
    when {
        path == "memories/active_memory.md" && text.isNotBlank() ->
            if (replace || memory.getActiveMemory().isEmpty()) memory.updateActiveMemory(text, "replace")
        path == "memories/memory_db/memory_meta.json" -> {
            if (replace || memory.getMetaJson() == "{}") memory.saveMetaJson(text)
            return false
        }
        path == "memories/skill_db/skill_meta.json" -> {
            if (replace || skills.getMetaJson() == "{}") skills.saveMetaJson(text)
            return false
        }
        path.startsWith("memories/skill_db/") -> {
            val name = path.removePrefix("memories/skill_db/")
            if (replace || name !in existingSkills) try {
                skills.createFile(name, text)
            } catch (_: Exception) {
                skills.editFile(name, content = text)
            }
        }
        path.startsWith("memories/memory_db/") -> {
            val name = path.removePrefix("memories/memory_db/")
            if (replace || name !in existingMemories) try {
                memory.createFile(name, text)
            } catch (_: Exception) {
                memory.editFile(name, text)
            }
        }
        else -> return false
    }
    return true
}
