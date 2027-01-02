package com.newoether.agora.assistant

import android.content.Context
import com.newoether.agora.data.ConversationSettings
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.data.repository.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** In which chats nobody takes a second look at the work, in step with the NOIR server. It travels with the kinds of the chats. */
internal class ChatReviews(
    private val read: suspend () -> Map<String, ConversationSettings>,
    private val write: suspend (String, off: Boolean) -> Unit,
    private val exists: suspend (String) -> Boolean,
    private val readBase: () -> Set<String>,
    private val writeBase: (Set<String>) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    constructor(settings: SettingsRepository, chats: ConversationRepository, context: Context) : this(
        { settings.settingsManager.conversationSettings.first() },
        { id, off -> settings.updateConversationSettings(id) { it.copy(secondLook = false.takeIf { off }) } },
        { chats.getConversation(it) != null },
        { context.getSharedPreferences("chat_kinds", Context.MODE_PRIVATE).getStringSet("reviews", null).orEmpty() },
        { context.getSharedPreferences("chat_kinds", Context.MODE_PRIVATE).edit().putStringSet("reviews", it).apply() },
    )

    private suspend fun off() = read().filterValues { it.secondLook == false }.keys

    /** [remote] has the chats whose name on the server is another one. [exchange] sends what changed here and returns everything the server has. */
    suspend fun sync(account: String, remote: Map<String, String>, exchange: suspend (Map<String, JsonArray>) -> NoirKinds): NoirKinds {
        val mark = "$account\n"
        val base = readBase().filter { it.startsWith(mark) }.mapTo(HashSet()) { it.removePrefix(mark) }
        val before = off()
        // A chat that is gone here did not get its second look back.
        val changed = (before - base) + (base - before).filter { exists(it) }
        val at = now()
        val answer = exchange(changed.associate { (remote[it] ?: it) to JsonArray(listOf(JsonPrimitive(it in before), JsonPrimitive(at))) })
        // An older server does not know about this.
        val there = answer.reviews ?: return answer
        val local = remote.entries.associate { it.value to it.key }
        val theirs = there.mapNotNull { (name, value) -> (local[name] ?: name).takeIf { (value.firstOrNull() as? JsonPrimitive)?.booleanOrNull == true } }.toSet()
        val after = off()
        val known = HashSet<String>()
        for (id in theirs + before + base) {
            val here = exists(id)
            val wanted = id in theirs
            // What was changed in the meantime goes out the next time.
            if (here && id in before == id in after && id in after != wanted) write(id, wanted)
            // A chat that is not here yet gets it once it is.
            if (wanted && (here || id in base)) known += id
        }
        writeBase(known.mapTo(HashSet()) { mark + it })
        return answer
    }
}
