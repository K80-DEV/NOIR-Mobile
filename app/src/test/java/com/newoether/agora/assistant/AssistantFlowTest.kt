package com.newoether.agora.assistant

import android.graphics.Bitmap
import com.newoether.agora.viewmodel.VoiceChatPhase
import com.newoether.agora.viewmodel.VoiceChatUiState
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantFlowTest {
    private var now = 1_000_000L
    private var ready = true
    private var settings: AssistantSettings? = AssistantSettings(loaded = true)
    private val chat = FakeChat()
    private val host = FakeHost()
    private val flow = AssistantFlow({ chat.takeIf { ready } }, { settings }, host, { now })

    private inner class FakeChat : AssistantChat {
        val calls = mutableListOf<String>()
        override val screen = AssistantScreen()
        override var conversationId: String? = "chat"
        override var working = false
        override var voice = VoiceChatUiState()
        override var canTalk = true
        override var controlsPhone = false
        override var lastUsedAt: Long? = null
        override var question: AssistantQuestion? = null
        var exchange = AssistantExchange()
        var accepts = true
        fun phase(phase: VoiceChatPhase) { voice = VoiceChatUiState(phase) }
        override fun exchange() = exchange
        override fun newChat() { calls += "new" }
        override fun useModel(model: String?) { if (model != null) calls += "model $model" }
        override fun releaseModel() { calls += "release" }
        override fun talk() { calls += "talk"; phase(VoiceChatPhase.LISTENING) }
        override fun hangUp() { calls += "hangUp"; phase(VoiceChatPhase.IDLE) }
        override fun toggleMute() { calls += "mute" }
        override suspend fun send(text: String): Boolean { calls += "send $text"; return accepts }
        override fun stop() { calls += "stop" }
        override fun answer(question: AssistantQuestion, answer: AssistantAnswer) {
            calls += "answer ${answer.choices} ${answer.text}"
            this.question = null
        }
        override fun speak(text: String) { calls += "speak $text" }
        override fun takeNotice(): String? = null
    }

    private inner class FakeHost : AssistantFlow.Host {
        var state = AssistantPanelState()
        val hints = mutableListOf<AssistantHint>()
        var hides = 0
        var comesBack = 0
        var mayComeBack = true
        var presented: String? = null
        override fun show(state: AssistantPanelState) { this.state = state }
        override fun hint(hint: AssistantHint) { hints += hint }
        override fun notice(text: String) = Unit
        override fun hide() { hides++; flow.hidden() }
        override fun comeBack(): Boolean { comesBack++; return mayComeBack }
        override fun presented(conversationId: String?) { presented = conversationId }
    }

    private fun open(locked: Boolean = false, microphone: Boolean = true) =
        flow.shown(locked, microphone, comingBack = false)

    private fun steps(milliseconds: Long): Boolean {
        val end = now + milliseconds
        while (now < end) {
            if (!flow.step()) return false
            now += 100
        }
        return true
    }

    @Test
    fun openingStartsANewChatAndListens() {
        open()
        steps(600)
        assertEquals(1, chat.calls.count { it == "new" })
        assertEquals(1, chat.calls.count { it == "talk" })
        assertEquals(AssistantStatus.LISTENING, host.state.status)
        assertEquals("chat", host.presented)
    }

    @Test
    fun aSoonReturnKeepsTheChatUnlessSwitchedOff() {
        chat.lastUsedAt = now - 60_000
        open()
        steps(600)
        assertFalse("new" in chat.calls)

        chat.lastUsedAt = now - 60_000
        settings = AssistantSettings(options = emptySet(), loaded = true)
        open()
        steps(600)
        assertTrue("new" in chat.calls)
        assertEquals(1, chat.calls.count { it == "talk" })
    }

    @Test
    fun anAnswerThatIsStillWrittenKeepsItsChat() {
        chat.working = true
        open()
        steps(600)
        assertFalse("new" in chat.calls)
    }

    @Test
    fun aLockedPhoneShowsAndDoesNothing() {
        chat.exchange = AssistantExchange("private", "secret")
        open(locked = true)
        assertFalse(steps(600))
        assertEquals(AssistantPanelState(AssistantStatus.LOCKED), host.state)
        flow.microphone()
        flow.stop()
        flow.newChat()
        runBlocking { flow.send("hello") }
        assertTrue(chat.calls.isEmpty())
        assertNull(flow.conversationId)
        assertNull(host.presented)
        assertFalse(flow.hidden())
    }

    private val question = AssistantQuestion(1, AssistantQuestion.Kind.CONFIRM, "Send?", listOf("Send", "Don't"))

    @Test
    fun aQuestionBringsThePanelBackOnceAndIsReadOut() {
        open()
        steps(600)
        chat.working = true
        chat.controlsPhone = true
        steps(300)
        assertFalse(flow.visible)
        chat.question = question
        steps(1_000)
        assertEquals(1, host.comesBack)
        flow.shown(locked = false, microphoneAllowed = true, comingBack = true)
        steps(500)
        assertTrue(flow.visible)
        assertEquals(question, host.state.question)
        assertEquals(1, chat.calls.count { it == "speak Send?" })
        flow.answer(question, listOf(0))
        assertEquals("answer [0] null", chat.calls.last())
        steps(300)
        assertNull(host.state.question.takeIf { flow.visible })
        assertFalse(flow.visible)
    }

    @Test
    fun aPanelTheUserClosedStaysClosed() {
        open()
        steps(600)
        chat.working = true
        flow.hidden()
        chat.question = question
        steps(1_000)
        assertEquals(0, host.comesBack)
    }

    @Test
    fun typingAnswersAQuestionButNotAPhoneRequest() {
        open()
        steps(600)
        chat.question = question
        runBlocking { flow.send("yes please") }
        assertEquals("answer [0] null", chat.calls.last())
        chat.question = question
        runBlocking { flow.send("say hi first") }
        assertEquals("answer [] say hi first", chat.calls.last())
        chat.question = question.copy(kind = AssistantQuestion.Kind.PHONE)
        runBlocking { flow.send("something else") }
        assertEquals("send something else", chat.calls.last())
    }

    @Test
    fun theLockScreenWorksWhenAllowed() {
        settings = AssistantSettings(options = AssistantOption.entries.toSet(), loaded = true)
        open(locked = true)
        steps(600)
        assertEquals(AssistantStatus.LISTENING, host.state.status)
    }

    @Test
    fun nothingHappensBeforeTheSwitchesAreRead() {
        settings = null
        open()
        steps(5_000)
        assertTrue(chat.calls.isEmpty())
        assertEquals(AssistantStatus.STARTING, host.state.status)
        assertFalse(steps(30_000))
        assertEquals(AssistantStatus.NOT_READY, host.state.status)
    }

    @Test
    fun withoutTheMicrophoneItOnlyTypes() {
        open(microphone = false)
        steps(5_000)
        assertFalse("talk" in chat.calls)
        assertTrue(host.state.microphoneMissing)
        assertEquals(AssistantStatus.READY, host.state.status)
    }

    @Test
    fun missingVoiceSetupIsExplainedOnce() {
        chat.canTalk = false
        open()
        steps(6_000)
        assertEquals(listOf(AssistantHint.NO_VOICE), host.hints)
    }

    @Test
    fun silenceEndsListeningButTypingDoesNot() {
        open()
        steps(15_000)
        flow.typing("hel")
        steps(30_000)
        assertFalse("hangUp" in chat.calls)
        flow.typing("")
        steps(21_000)
        assertTrue("hangUp" in chat.calls)
    }

    @Test
    fun closingEndsTheCallSoonAfter() {
        open()
        steps(600)
        assertTrue(flow.hidden())
        assertNull(host.presented)
        assertFalse(steps(3_000))
        assertTrue(chat.calls.containsAll(listOf("hangUp", "release")))
    }

    @Test
    fun closingLetsTheAnswerFinish() {
        open()
        steps(600)
        chat.phase(VoiceChatPhase.AI_SPEAKING)
        flow.hidden()
        assertTrue(steps(120_000))
        assertFalse("hangUp" in chat.calls)
        chat.phase(VoiceChatPhase.IDLE)
        assertFalse(steps(3_000))
        assertTrue("release" in chat.calls)
    }

    @Test
    fun closingWhileTheUserSpeaksStopsListeningAtOnce() {
        open()
        steps(600)
        chat.phase(VoiceChatPhase.USER_SPEAKING)
        flow.hidden()
        assertTrue("hangUp" in chat.calls)
    }

    @Test
    fun backgroundListeningHasALimit() {
        settings = AssistantSettings(options = setOf(AssistantOption.BACKGROUND, AssistantOption.LISTEN), loaded = true)
        open()
        steps(600)
        flow.hidden()
        assertTrue(steps(50_000))
        assertFalse("hangUp" in chat.calls)
        assertFalse(steps(20_000))
        assertTrue("hangUp" in chat.calls)
    }

    @Test
    fun phoneControlHidesThePanelAndBringsItBack() {
        open()
        steps(600)
        chat.working = true
        chat.controlsPhone = true
        assertTrue(steps(5_000))
        assertEquals(1, host.hides)
        assertFalse("hangUp" in chat.calls)

        chat.working = false
        chat.controlsPhone = false
        assertFalse(steps(1_000))
        assertEquals(1, host.comesBack)

        val news = chat.calls.count { it == "new" }
        flow.shown(locked = false, microphoneAllowed = true, comingBack = true)
        assertTrue(steps(1_000))
        assertEquals(news, chat.calls.count { it == "new" })
        assertEquals(1, chat.calls.count { it == "talk" })
    }

    @Test
    fun aRefusedReturnEndsTheSession() {
        host.mayComeBack = false
        open()
        steps(600)
        chat.working = true
        chat.controlsPhone = true
        steps(500)
        chat.working = false
        chat.controlsPhone = false
        assertFalse(steps(500))
        assertTrue("hangUp" in chat.calls)
    }

    @Test
    fun anOpenedAppGetsTheScreenAndThePanelStaysAway() {
        open()
        steps(600)
        flow.makeRoom()
        assertEquals(1, host.hides)
        assertFalse(steps(5_000))
        assertEquals(0, host.comesBack)
        assertTrue("release" in chat.calls)
    }

    @Test
    fun aNewPictureReplacesTheOldOneAndIsForgottenAtTheEnd() {
        chat.screen.set(mockk<Bitmap>())
        open(microphone = false)
        steps(200)
        assertFalse(host.state.screenAvailable)
        flow.picture { it.set(mockk<Bitmap>()) }
        steps(200)
        assertTrue(host.state.screenAvailable)
        flow.toggleScreen()
        steps(200)
        assertTrue(host.state.screenAttached)
        flow.finish()
        assertFalse(chat.screen.available)
        assertFalse(chat.screen.attached)
    }

    @Test
    fun aPictureThatArrivesBeforeTheChatIsKept() {
        ready = false
        open(microphone = false)
        steps(1_000)
        flow.picture { it.set(mockk<Bitmap>()) }
        steps(1_000)
        ready = true
        steps(500)
        assertTrue(host.state.screenAvailable)
    }

    @Test
    fun toolsAreNamed() {
        chat.working = true
        open()
        val names = mapOf(
            "phone_tap" to AssistantStatus.USING_PHONE, "device_alarm" to AssistantStatus.USING_PHONE,
            "web_search" to AssistantStatus.SEARCHING, "read_memory" to AssistantStatus.REMEMBERING,
            "run_shell" to AssistantStatus.USING_TOOL,
        )
        for ((tool, status) in names) {
            chat.exchange = AssistantExchange(tool = tool)
            flow.step()
            assertEquals(tool, status, host.state.status)
        }
    }

    @Test
    fun aRefusedMessageIsReported() {
        chat.accepts = false
        open(microphone = false)
        steps(200)
        runBlocking { flow.send("hi") }
        assertEquals(listOf(AssistantHint.NOT_SENT), host.hints)
    }
}
