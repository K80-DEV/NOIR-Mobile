package com.newoether.agora.data

/** Words that occur in Portuguese only. There "Agora" means "now". */
private val PORTUGUESE = Regex("(?<![a-zà-ú])(não|você|vocês|uma|são|é)(?![a-zà-ú])")

// Leaves paths, links, file names and the separate Agora Desktop app alone.
private val AGORA_NAME = Regex("(?<![A-Za-z0-9_/.:@-])Agora(?![A-Za-z0-9_/]|\\.[A-Za-z0-9_]| Desktop)")

/** The markers that Agora has put around messages and app data. */
private val AGORA_TAG = Regex("agora_(user_message|runtime_context|compact_control)")

/** Gives prompt text from Agora the names that NOIR uses. The NOIR server follows the same rule. */
internal fun noirNames(text: String): String {
    val tags = AGORA_TAG.replace(text, "noir_$1")
    return if (PORTUGUESE.containsMatchIn(tags.lowercase())) tags else AGORA_NAME.replace(tags, "NOIR")
}

internal fun SystemPromptEntry.withNoirNames(): SystemPromptEntry {
    fun List<PromptTemplateItem>.renamed() = map {
        if (it.type == PromptItemType.CUSTOM) it.copy(value = noirNames(it.value)) else it
    }
    return copy(
        title = noirNames(title), content = noirNames(content),
        systemItems = systemItems.renamed(), userItems = userItems.renamed(), assistantItems = assistantItems.renamed(),
        userPrependItems = userPrependItems.renamed(), userPostpendItems = userPostpendItems.renamed(),
    )
}
