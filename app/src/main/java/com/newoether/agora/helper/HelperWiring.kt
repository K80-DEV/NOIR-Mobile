package com.newoether.agora.helper

import android.content.Context
import android.service.notification.StatusBarNotification
import com.newoether.agora.NoirApplication
import com.newoether.agora.R
import com.newoether.agora.assistant.DeviceContacts
import com.newoether.agora.assistant.DeviceQuestion
import com.newoether.agora.assistant.DeviceReplies
import com.newoether.agora.assistant.NoirNotificationService
import com.newoether.agora.assistant.addressesIn
import com.newoether.agora.automation.isLocalModel
import com.newoether.agora.data.AgentName
import com.newoether.agora.data.BackupPart
import com.newoether.agora.di.AppContainer
import com.newoether.agora.profile.Outgoing
import com.newoether.agora.profile.ProfileKeys
import com.newoether.agora.profile.ProfileNote
import com.newoether.agora.profile.Sending
import com.newoether.agora.profile.people
import com.newoether.agora.profile.text
import com.newoether.agora.util.DebugLog
import com.newoether.agora.viewmodel.oneAnswer
import kotlinx.coroutines.CancellationException
import com.newoether.agora.planner.Planner
import com.newoether.agora.planner.PlannerBook
import com.newoether.agora.planner.PlannerState
import com.newoether.agora.reminders.Reminder
import com.newoether.agora.reminders.Reminders
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import java.io.File
import java.util.Locale

/** Joins the helper with the notifications, the mailboxes, the calendar and the models. */
internal class HelperService(
    private val container: AppContainer, val context: Context, private val scope: CoroutineScope,
) : HelperWork {
    val mail = HelperMail(container.connectors)
    val helper = Helper(HelperStore(File(context.noBackupFilesDir, "helper.json")), scope, this)
    private val notices = HelperNotifier(context) { book.ready }
    private val chats = DeviceReplies(
        context, DeviceContacts(context), DeviceQuestion(null, container.askUserController, { true }) { id, words -> context.getString(id, *words) }, { helper.state.value.options.apps },
    )
    private val planner = Planner.of(context)
    override val book = PlannerBook(planner, HelperCalendar(context), scope)
    override val language: String get() = Locale.getDefault().getDisplayLanguage(Locale.ENGLISH)

    fun start() {
        HelperGate.service = this
        val reminders = Reminders.of(context)
        container.settingsManager.backupParts.add("reminders", BackupPart({ Json.encodeToJsonElement(reminders.all()) }) { saved -> reminders.restore(Json { ignoreUnknownKeys = true }.decodeFromJsonElement<List<Reminder>>(saved)) })
        container.settingsManager.backupParts.add("planner", BackupPart({ Json.encodeToJsonElement(planner.load()) }) { saved -> planner.restore(Json { ignoreUnknownKeys = true }.decodeFromJsonElement<PlannerState>(saved)); planner.plan() })
        scope.launch(Dispatchers.IO) { runCatching { reminders.due(); planner.plan() }.onFailure { DebugLog.w("Helper", "The reminders were not set", it) } }
        container.settingsManager.backupParts.add("helper", BackupPart(
            // Agreeing to a model on the internet, and quiet times, are not things to restore somewhere else.
            { Json.encodeToJsonElement(helper.store.load().options.copy(agreed = emptySet(), quiet = emptyList(), mails = emptySet())) },
        ) { saved -> val from = Json { ignoreUnknownKeys = true }.decodeFromJsonElement<HelperOptions>(saved); helper.options { from.copy(agreed = it.agreed, quiet = it.quiet, mails = it.mails) } })
        scope.launch(Dispatchers.IO) {
            helper.store.load()
            helper.state.map { it.options.on to if (it.options.mails.isEmpty()) 0 else it.options.minutes }.distinctUntilChanged()
                .collect { (on, minutes) -> HelperWorker.schedule(context, if (on) minutes else 0) }
        }
        scope.launch(Dispatchers.IO) { helper.store.state.map { it.options.quiet }.distinctUntilChanged().collect { HelperGate.quiet = it } }
        scope.launch(Dispatchers.IO) { helper.store.load(); caughtUp() }
    }

    /** What came while NOIR was not running and is still open. */
    fun caughtUp() = NoirNotificationService.open(context).orEmpty().forEach(::posted)

    fun posted(shown: StatusBarNotification) {
        val options = helper.state.value.options
        if (!options.on || shown.packageName !in options.apps) return
        val seen = runCatching { HelperNotes.read(context, shown) }.onFailure { DebugLog.w("Helper", "A notification could not be read", it) }.getOrNull() ?: return
        scope.launch(Dispatchers.IO) { if (seen.answered) helper.handled(seen.app, seen.chat) else helper.offer(seen.messages) }
    }

    /** The app took its notification away, so the chat was opened. If the user swiped it away, the question stays. */
    fun gone(shown: StatusBarNotification, byApp: Boolean) {
        if (!byApp || shown.packageName !in helper.state.value.options.apps) return
        val seen = runCatching { HelperNotes.read(context, shown) }.getOrNull() ?: return
        scope.launch(Dispatchers.IO) { helper.handled(seen.app, seen.chat) }
    }

    /** Looks at the mailboxes. Mail that was there before the user chose the mailbox is left alone. */
    suspend fun check(): Boolean {
        val state = helper.store.load()
        if (!state.options.on || state.options.mails.isEmpty() || !mayRead()) return helper.wake()
        var whole = true
        for (box in state.options.mails) try {
            val mark = { id: String -> "mail/$box/$id" }
            val unread = mail.unread(box)
            val time = System.currentTimeMillis()
            val fresh = if (box in state.since) unread.filterKeys { mark(it) !in state.seen } else emptyMap()
            val failed = mutableSetOf<String>()
            val read = fresh.mapNotNull { (id, row) ->
                try {
                    mail.read(box, id, row)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    DebugLog.w("Helper", "A mail could not be read", failure)
                    failed += id
                    null
                }
            }
            if (failed.isNotEmpty()) whole = false
            // Taken in first: if Android stops NOIR in between, a mail is read twice instead of never.
            helper.offer(read)
            helper.store.update { old -> old.copy(seen = old.seen + (unread.keys - failed).associate { mark(it) to time }, since = old.since + (box to (old.since[box] ?: time))) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            DebugLog.w("Helper", "A mailbox could not be read", failure)
            whole = false
        }
        return helper.wake() && whole
    }

    fun model(writing: Boolean): String = helper.state.value.options.let { if (writing) it.writes else it.reads }?.takeIf { it.isNotBlank() } ?: container.settingsRepository.selectedModel.value

    /** The service on the internet that [model] belongs to, or null if it runs on the phone or at home. */
    fun online(model: String): String? = if (container.providerRegistry.isLocalModel(model)) null else container.providerRegistry.providerForModel(model)

    override suspend fun mayRead(): Boolean {
        container.settingsRepository.awaitInitialLoad()
        container.providerRegistry.awaitInitialSync()
        return online(model(false))?.let { it in helper.store.load().options.agreed } != false
    }

    override suspend fun ask(writing: Boolean, rules: String, question: String): String {
        container.settingsRepository.awaitInitialLoad()
        container.providerRegistry.awaitInitialSync()
        val model = model(writing)
        online(model)?.let { if (it !in helper.store.load().options.agreed) throw IllegalStateException(context.getString(R.string.helper_not_agreed, it)) }
        return oneAnswer(container.settingsRepository, container.providerRegistry, model, rules, question)
    }

    private fun outgoing(source: Incoming) = Outgoing(
        if (source.kind == SourceKind.MAIL) "email" else source.appName, if (source.kind == SourceKind.MAIL) addressesIn(source.appName) else emptyList(),
        listOf(source.chat, source.sender, source.address).filter { it.isNotEmpty() },
    )

    override suspend fun about(source: Incoming): List<String> {
        val fields = container.profile.profiles.load()
        fun part(label: String, text: String) = if (text.isBlank()) "" else "$label: $text"
        return listOf(
            part("The user's name", fields.text(ProfileKeys.USER_NAME)), part("How the user writes", fields.text(ProfileKeys.USER_STYLE)),
            part("How to write in this case, more important than the usual style", Sending.find(fields, outgoing(source)) { it.style }),
            part("Messages that the user wrote, as examples of their style only", fields.text(ProfileKeys.USER_EXAMPLES).take(4000)),
        ) + fields.people().filter { ProfileNote.named(it, "${source.chat}\n${source.sender}") }.take(3).map { "Who this is: ${it.line()}" }
    }

    /** From a connected mailbox, and not from the notification of a mail app. */
    private fun isBox(source: Incoming) = source.app in container.connectors.entries.value

    override suspend fun signed(source: Incoming, text: String) = container.profile.signer.sign(text, outgoing(source), null)

    override suspend fun send(source: Incoming, text: String): String? =
        if (isBox(source)) mail.send(source, text) else chats.answer(source.ref, text)

    override suspend fun isUnread(source: Incoming): Boolean? =
        if (isBox(source)) mail.isUnread(source) else NoirNotificationService.open(context)?.any { it.key == source.ref }

    override suspend fun remind(text: String, at: java.time.LocalDateTime, source: Incoming) {
        Reminders.of(context).add(text, at, from = context.getString(R.string.helper_from, source.appName, source.sender))
    }

    override fun tell(card: Card) = notices.tell(card)
    override fun tellMissed(cards: List<Card>) = notices.tellMissed(cards)
    override fun hush(card: String) = notices.hush(card)
    override fun wakeAt(time: Long) = HelperWorker.wakeAt(context, time)

    override fun notes(source: Incoming, snippet: Boolean): String = buildString {
        append(context.getString(R.string.helper_note, AgentName.current ?: "NOIR", source.appName, source.sender))
        if (snippet) append("\n\n\u201c").append((if (source.kind == SourceKind.MAIL && source.subject.length > 1) source.subject + "\n" else "") + source.text.take(400)).append(if (source.text.length > 400) "\u2026\u201d" else "\u201d")
    }
}

/** For Android's services, which can start before everything else is ready. */
internal object HelperGate {
    @Volatile var service: HelperService? = null
    @Volatile var quiet: List<Quiet> = emptyList()

    /** The user wants no automatic notifications at all for now. */
    fun allQuiet() = quiet.any { it.scope == QuietScope.ALL && it.until > System.currentTimeMillis() }

    suspend fun await(context: Context): HelperService? = service ?: (context.applicationContext as? NoirApplication)?.awaitContainer()?.helper
}
