package com.newoether.agora.profile

import com.newoether.agora.R
import com.newoether.agora.data.BackupPart
import com.newoether.agora.data.agentName
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.data.saveAgentName
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.Participant
import com.newoether.agora.model.isContextCompact
import com.newoether.agora.sync.noir.NoirConnection
import com.newoether.agora.sync.noir.NoirHttpException
import com.newoether.agora.tool.LinkHistory
import com.newoether.agora.tool.linkChain
import com.newoether.agora.util.DebugLog
import com.newoether.agora.viewmodel.AskUserController
import com.newoether.agora.viewmodel.GenerationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import java.io.File

/** What the model reads about the user in this chat. */
internal suspend fun Profiles.note(messages: List<ChatMessage>, tool: Boolean): String? =
    ProfileNote.of(load(), messages.filter { it.participant == Participant.USER || it.isContextCompact() }.joinToString("\n") { it.text }, tool)

/** The profile of this phone and its way to the NOIR server. */
internal class ProfileService(
    private val settings: SettingsManager,
    private val connection: () -> NoirConnection,
    private val scope: CoroutineScope,
    val profiles: Profiles = Profiles(
        File(settings.context.filesDir, "profile.json"), { settings.agentName.first() }, settings::saveAgentName,
    ),
) {
    val signer = profiles.signer()
    private val agentNames = settings.agentName
    private val one = Mutex()

    fun start() {
        settings.backupParts.add("profile", BackupPart({ Json.encodeToJsonElement(profiles.load()) }) { profiles.merge(Json.decodeFromJsonElement<ProfileFields>(it)) })
        scope.launch { agentNames.collect { profiles.noteAgentName() } }
        // Whoever types changes the text many times. The last one is sent.
        scope.launch {
            combine(connection().account, profiles.fields) { account, _ -> account }.collectLatest { account ->
                delay(WAIT_MS)
                if (account != null && profiles.waiting(account.id)) sync()
            }
        }
    }

    fun tool(conversations: ConversationRepository, askUser: AskUserController) =
        ProfileToolProvider(profiles, ProfileGuard(conversations, askUser) { settings.context.getString(it) }::ask)

    /** For a page that closes while something is not stored yet. */
    fun save(values: Map<String, JsonElement>) {
        scope.launch { profiles.change(values) }
    }

    /** Never throws: without a connection both sides keep what they have. */
    suspend fun sync() = one.withLock {
        val connection = connection()
        val account = connection.account.value ?: return@withLock
        if (connection.leavesOut(com.newoether.agora.sync.noir.NoirSyncPart.PROFILE)) return@withLock
        try {
            profiles.sync(account.id) { account.api.profile(it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (connection.checkSession(account, failure)) return@withLock
            // An older server has no profiles yet.
            if ((failure as? NoirHttpException)?.status != 404) DebugLog.w("Profiles", "The profile was not synced", failure)
        }
    }

    private companion object { const val WAIT_MS = 1500L }
}

/** Once a chat holds text from outside, a change waits for the user. Returns null if it may be made. */
internal class ProfileGuard(
    private val conversations: ConversationRepository,
    private val askUser: AskUserController,
    private val text: (Int) -> String,
) {
    suspend fun ask(change: String, ctx: GenerationContext): String? {
        val chat = ctx.conversationId ?: return "This only works inside a chat."
        val outside = try {
            linkChain(conversations, chat).let { all -> all.any { it.second } || LinkHistory().apply { all.forEach { (messages, child) -> add(messages, child) } }.outside }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            true
        }
        if (!outside) return null
        val yes = text(R.string.profile_ask_yes)
        // Characters that could disguise the text, such as direction marks, are shown as codes.
        val shown = change.map { if (it == '\n' || !Character.isISOControl(it) && Character.getType(it) != Character.FORMAT.toInt()) "$it" else "\\u%04x".format(it.code) }.joinToString("")
        val request = askUser.open(
            conversationId = chat, question = text(R.string.profile_ask) + "\n\n" + shown, options = listOf(yes, text(R.string.profile_ask_no)),
            allowMultiple = false, blocking = true, runId = ctx.toolEffectIdentity?.runId, confirm = true,
        )
        val answer = try {
            askUser.awaitAnswers(listOf(request), QUESTION_MS).first()
        } finally {
            askUser.abandon(request.id)
        }
        if (answer.choices.singleOrNull() == yes) return null
        return (if (answer.answered) "The user did not allow this change." else "The user did not answer.") + " Do not retry."
    }

    private companion object { const val QUESTION_MS = 300_000L }
}
