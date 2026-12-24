package com.newoether.agora.assistant

import com.newoether.agora.viewmodel.VoiceChatPhase

internal enum class AssistantStatus {
    STARTING, NOT_READY, LOCKED, PREPARING, READY, LISTENING, MUTED, THINKING, SPEAKING,
    SEARCHING, USING_PHONE, REMEMBERING, USING_TOOL,
}

internal enum class AssistantHint { NO_VOICE, NOT_SENT }

/** What the panel shows. */
internal data class AssistantPanelState(
    val status: AssistantStatus = AssistantStatus.STARTING,
    val tool: String? = null,
    /** Sound level bars, or null while the microphone is off and nothing is read out. */
    val bars: List<Float>? = null,
    val microphoneOn: Boolean = false,
    val canStop: Boolean = false,
    val screenAvailable: Boolean = false,
    val screenAttached: Boolean = false,
    val exchange: AssistantExchange = AssistantExchange(),
    val microphoneMissing: Boolean = false,
    val question: AssistantQuestion? = null,
)

/**
 * Decides what the panel does from one moment to the next: when it listens, when it hides because
 * another app needs the screen, and when a closed panel is really done. [step] is called a few
 * times a second for as long as it returns true.
 */
internal class AssistantFlow(
    private val chat: () -> AssistantChat?,
    /** Null until the stored switches were read. */
    private val settings: () -> AssistantSettings?,
    private val host: Host,
    private val now: () -> Long,
) {
    interface Host {
        fun show(state: AssistantPanelState)
        fun hint(hint: AssistantHint)
        fun notice(text: String)
        fun hide()

        /** Shows the panel again after an app was controlled. False if Android refused. */
        fun comeBack(): Boolean

        /** Conversation the user can see in the panel, or null. */
        fun presented(conversationId: String?)
    }

    @Volatile
    var visible = false
        private set
    var blocked = false
        private set
    private var admitted = false
    private var resumed = false
    private var locked = false
    private var microphoneAllowed = false
    private var typing = false
    private var wantsTalk = false
    private var wantsNewChat = false
    private var leaving = false
    private var handedOver = false

    /** The panel closed to make room, not because the user closed it, so a question may open it again. */
    private var stoodAside = false
    private var asked: AssistantQuestion? = null
    private var readOut: AssistantQuestion? = null
    private var since = 0L
    private var quietSince = 0L
    private var leftAt = 0L
    private var pendingPicture: (AssistantChat) -> Unit = {}

    /** The panel opened. [comingBack] is true when [Host.comeBack] did it. */
    fun shown(locked: Boolean, microphoneAllowed: Boolean, comingBack: Boolean) {
        visible = true
        leaving = false
        handedOver = false
        stoodAside = false
        blocked = false
        this.locked = locked
        this.microphoneAllowed = microphoneAllowed
        resumed = comingBack && admitted
        admitted = false
        since = now()
        quietSince = since
        if (!resumed) {
            wantsTalk = false
            wantsNewChat = false
            pendingPicture = { it.screen.set(null) }
        }
        host.show(AssistantPanelState(microphoneMissing = !microphoneAllowed))
    }

    /** The panel closed, whoever closed it. Returns whether [step] is still needed. */
    fun hidden(): Boolean {
        visible = false
        host.presented(null)
        if (blocked || !admitted) return false
        val chat = chat() ?: return false
        chat.lastUsedAt = now()
        stoodAside = handedOver
        if (handedOver) {
            handedOver = false
            return true
        }
        if (chat.voice.phase == VoiceChatPhase.USER_SPEAKING && AssistantOption.BACKGROUND !in options()) {
            chat.hangUp()
        }
        leaving = true
        leftAt = now()
        return true
    }

    /** Another app was opened on the user's behalf: the panel gets out of the way, the answer goes on. */
    fun makeRoom() {
        if (!visible || !admitted) return
        leaving = true
        leftAt = now()
        handedOver = true
        host.hide()
    }

    fun step(): Boolean {
        val now = now()
        if (blocked) return false
        val settings = settings()
        val chat = chat()
        if (chat == null || settings == null) {
            val late = now - since > START_LIMIT_MS
            if (visible) {
                show(AssistantPanelState(if (late) AssistantStatus.NOT_READY else AssistantStatus.STARTING))
            }
            return visible && !late
        }
        if (!admitted && !admit(chat, settings, now)) return false
        pendingPicture(chat)
        pendingPicture = {}
        if (wantsNewChat) {
            // An answer that is still being written keeps its chat.
            wantsNewChat = false
            if (!chat.working) {
                chat.newChat()
                since = now
                return true
            }
        }
        chat.useModel(settings.model)

        val controlsPhone = chat.controlsPhone
        val question = chat.question
        if (!visible && stoodAside && question != null) {
            // Once per question. If Android refuses, the notification asks instead.
            if (asked != question) {
                asked = question
                host.comeBack()
            }
            leftAt = now
            return true
        }
        if (visible && controlsPhone && chat.working && question == null) {
            handedOver = true
            host.hide()
            return true
        }
        if (!visible && !leaving && !controlsPhone) {
            if (chat.working) return true
            if (!host.comeBack()) finish(chat)
            return false
        }
        if (leaving) return stillLeaving(chat, settings, now)
        if (!visible) return true
        talkAndRest(chat, now)
        present(chat)
        return true
    }

    /** Checks the lock screen first. Nothing of a chat is shown and nothing listens before that. */
    private fun admit(chat: AssistantChat, settings: AssistantSettings, now: Long): Boolean {
        if (locked && AssistantOption.LOCKED !in settings) {
            blocked = true
            host.show(AssistantPanelState(AssistantStatus.LOCKED))
            return false
        }
        admitted = true
        if (resumed) return true
        wantsTalk = microphoneAllowed && AssistantOption.LISTEN in settings
        val last = chat.lastUsedAt
        wantsNewChat = last == null || since - last > KEEP_MS || AssistantOption.KEEP !in settings
        since = now
        quietSince = now
        return true
    }

    private fun stillLeaving(chat: AssistantChat, settings: AssistantSettings, now: Long): Boolean {
        val phase = chat.voice.phase
        if (chat.working || phase in BUSY) leftAt = now
        val patience = if (AssistantOption.BACKGROUND in settings && phase != VoiceChatPhase.IDLE) {
            BACKGROUND_MS
        } else {
            LEAVE_MS
        }
        if (now - leftAt <= patience) return true
        finish(chat)
        return false
    }

    private fun talkAndRest(chat: AssistantChat, now: Long) {
        if (wantsTalk && now - since > TALK_DELAY_MS) {
            if (chat.canTalk) {
                wantsTalk = false
                quietSince = now
                chat.talk()
            } else if (now - since > TALK_LIMIT_MS) {
                wantsTalk = false
                host.hint(AssistantHint.NO_VOICE)
            }
        }
        val listening = chat.voice.phase == VoiceChatPhase.LISTENING
        if (!listening || typing) quietSince = now
        if (listening && now - quietSince > QUIET_MS) chat.hangUp()
    }

    private fun present(chat: AssistantChat) {
        host.presented(chat.conversationId)
        val voice = chat.voice
        val working = chat.working
        val exchange = chat.exchange()
        val open = voice.isSessionOpen && !voice.isMuted
        val question = chat.question
        if (question != null && question != readOut) {
            readOut = question
            chat.speak(question.spoken)
        }
        chat.takeNotice()?.let(host::notice)
        val tool = exchange.tool?.takeIf { working }
        show(
            AssistantPanelState(
                status = status(voice.phase, voice.isMuted, working, tool),
                tool = tool,
                bars = voice.spectrumBars.takeIf { open },
                microphoneOn = open,
                canStop = working || voice.phase == VoiceChatPhase.THINKING ||
                    voice.phase == VoiceChatPhase.AI_SPEAKING,
                screenAvailable = chat.screen.available,
                screenAttached = chat.screen.attached,
                exchange = exchange,
                question = question,
            ),
        )
    }

    private fun show(state: AssistantPanelState) = host.show(state.copy(microphoneMissing = !microphoneAllowed))

    private fun status(phase: VoiceChatPhase, muted: Boolean, working: Boolean, tool: String?) = when {
        tool != null -> toolStatus(tool)
        muted -> AssistantStatus.MUTED
        phase == VoiceChatPhase.CONNECTING -> AssistantStatus.PREPARING
        phase == VoiceChatPhase.USER_SPEAKING -> AssistantStatus.LISTENING
        phase == VoiceChatPhase.AI_SPEAKING -> AssistantStatus.SPEAKING
        phase == VoiceChatPhase.THINKING || working -> AssistantStatus.THINKING
        phase == VoiceChatPhase.LISTENING -> AssistantStatus.LISTENING
        wantsTalk -> AssistantStatus.PREPARING
        else -> AssistantStatus.READY
    }

    private fun toolStatus(tool: String) = when {
        tool.startsWith("phone_") || tool.startsWith(DeviceToolProvider.PREFIX) -> AssistantStatus.USING_PHONE
        "memor" in tool -> AssistantStatus.REMEMBERING
        tool.startsWith("web") || "search" in tool -> AssistantStatus.SEARCHING
        else -> AssistantStatus.USING_TOOL
    }

    /** Ends what the panel started. The chat itself stays in the app. */
    fun finish() {
        chat()?.takeIf { admitted }?.let(::finish)
    }

    private fun finish(chat: AssistantChat) {
        chat.lastUsedAt = now()
        chat.hangUp()
        chat.releaseModel()
        chat.screen.set(null)
        admitted = false
    }

    private fun options(): AssistantSettings = settings() ?: AssistantSettings(options = emptySet())

    // What the user does in the panel.

    private fun usable(): AssistantChat? = if (blocked || !admitted) null else chat()

    /** Runs [set] once the chat is there. The screen's picture can arrive before that. */
    fun picture(set: (AssistantScreen) -> Unit) {
        val earlier = pendingPicture
        pendingPicture = { earlier(it); set(it.screen) }
    }

    fun microphone() {
        val chat = usable() ?: return
        quietSince = now()
        when {
            chat.voice.phase != VoiceChatPhase.IDLE -> chat.toggleMute()
            chat.canTalk -> chat.talk()
            else -> {
                wantsTalk = true
                since = quietSince
            }
        }
    }

    fun typing(text: String) {
        typing = text.isNotBlank()
    }

    suspend fun send(text: String) {
        val chat = usable() ?: return
        typing = false
        quietSince = now()
        val question = chat.question
        if (question != null && (question.kind == AssistantQuestion.Kind.OPEN || question.kind == AssistantQuestion.Kind.CONFIRM)) {
            chat.answer(question, spokenAnswer(question, text) ?: AssistantAnswer(text = text))
            return
        }
        if (!chat.send(text)) host.hint(AssistantHint.NOT_SENT)
    }

    fun answer(question: AssistantQuestion, choices: List<Int>) {
        usable()?.answer(question, AssistantAnswer(choices))
    }

    fun stop() {
        usable()?.stop()
    }

    fun toggleScreen() {
        usable()?.screen?.let { it.attached = it.available && !it.attached }
    }

    fun newChat() {
        val chat = usable() ?: return
        val talking = chat.voice.phase != VoiceChatPhase.IDLE
        chat.newChat()
        since = now() + NEW_CHAT_PAUSE_MS
        wantsTalk = talking
    }

    val conversationId: String? get() = usable()?.conversationId

    private companion object {
        const val START_LIMIT_MS = 25_000L
        const val KEEP_MS = 10 * 60_000L
        const val TALK_DELAY_MS = 300L
        const val TALK_LIMIT_MS = 2_500L
        const val QUIET_MS = 20_000L
        const val LEAVE_MS = 1_500L
        const val BACKGROUND_MS = 60_000L
        const val NEW_CHAT_PAUSE_MS = 400L
        val BUSY = setOf(VoiceChatPhase.THINKING, VoiceChatPhase.AI_SPEAKING, VoiceChatPhase.USER_SPEAKING)
    }
}
