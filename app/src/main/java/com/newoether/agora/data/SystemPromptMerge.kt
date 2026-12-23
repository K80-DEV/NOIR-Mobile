package com.newoether.agora.data

import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal data class PromptImportResult(
    val importedCount: Int = 0,
    val idMap: Map<String, String> = emptyMap(),
    val availableIds: Set<String> = emptySet(),
) {
    fun resolve(id: String?): String? =
        id?.let { original -> idMap[original] ?: original.takeIf(availableIds::contains) }
}

/** The prompt list to save and the id resolution it implies; nothing is written here. */
internal class PromptPlan(
    val prompts: List<SystemPromptEntry>,
    val result: PromptImportResult,
    /** To remember once the list is saved. */
    val known: Map<String, ImportedLibrary.Known>,
)

/**
 * Prompts have no time of change. So [known] tells which side changed since the last import: a prompt that changed only
 * in the backup is updated, one that changed only here stays, and only one that changed on both sides is kept twice.
 */
internal fun planSystemPrompts(
    imported: List<SystemPromptEntry>,
    current: List<SystemPromptEntry>,
    replace: Boolean,
    known: Map<String, ImportedLibrary.Known>,
): PromptPlan {
    val merged = if (replace) imported.toMutableList() else current.toMutableList()
    val idMap = mutableMapOf<String, String>()
    val remember = mutableMapOf<String, ImportedLibrary.Known>()
    for (prompt in imported) {
        val target = if (replace) prompt else merged.place(prompt, known["prompt:" + prompt.id])
        idMap[prompt.id] = target.id
        remember["prompt:" + prompt.id] =
            ImportedLibrary.Known(prompt.sha(), target.id, target.title, prompt.title)
    }
    return PromptPlan(
        prompts = merged,
        result = PromptImportResult(
            importedCount = imported.size,
            idMap = idMap,
            availableIds = merged.mapTo(mutableSetOf()) { it.id },
        ),
        known = remember,
    )
}

/** Puts [prompt] into the list where needed and returns the entry that stands for it now. */
private fun MutableList<SystemPromptEntry>.place(
    prompt: SystemPromptEntry,
    last: ImportedLibrary.Known?,
): SystemPromptEntry {
    firstOrNull { it == prompt }?.let { return it }
    val index = indexOfFirst { it.id == (last?.target ?: prompt.id) }
    if (index >= 0) {
        val here = this[index]
        val title = if (last != null && here.title == last.title && prompt.title != last.sourceTitle &&
            none { it.title == prompt.title }
        ) prompt.title else here.title
        when {
            here.sha() == prompt.sha() || here.sha() == last?.sha -> {
                // Same text, or changed only in the backup.
                this[index] = prompt.copy(id = here.id, title = title)
                return this[index]
            }
            prompt.sha() == last?.sha -> return here
        }
    }
    // An earlier import may have added the same copy already.
    val copyTitle = Regex(Regex.escape(prompt.title) + """( \(imported\)( \d+)?)?""")
    firstOrNull { it.sha() == prompt.sha() && copyTitle.matches(it.title) }?.let { return it }
    return addCopy(prompt)
}

private fun MutableList<SystemPromptEntry>.addCopy(prompt: SystemPromptEntry): SystemPromptEntry {
    val titles = mapTo(mutableSetOf()) { it.title }
    var title = prompt.title
    if (title in titles) {
        val base = "${prompt.title} (imported)"
        title = base
        var suffix = 2
        while (title in titles) title = "$base ${suffix++}"
    }
    val copy = prompt.copy(id = if (any { it.id == prompt.id }) UUID.randomUUID().toString() else prompt.id, title = title)
    add(copy)
    return copy
}

private fun SystemPromptEntry.sha() = ImportedLibrary.sha(Json.encodeToString(copy(id = "", title = "")))
