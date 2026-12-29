package com.newoether.agora.ui.meeting

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.data.SpeechEngineType
import com.newoether.agora.data.SpeechRecognitionConfig
import com.newoether.agora.data.SpeechRecognitionSettings
import com.newoether.agora.meeting.Cleanup
import com.newoether.agora.meeting.Fix
import com.newoether.agora.meeting.Meeting
import com.newoether.agora.meeting.MeetingShare
import com.newoether.agora.meeting.MeetingState
import com.newoether.agora.meeting.Meetings
import com.newoether.agora.meeting.Person
import com.newoether.agora.meeting.Turn
import com.newoether.agora.meeting.WavWriter
import com.newoether.agora.speech.LocalSpeechEngine
import com.newoether.agora.speech.LocalSpeechModelStore
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MeetingScreensTest {
    @get:Rule val compose = createComposeRule()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val settings = MutableStateFlow(SpeechRecognitionSettings())
    private val shared = mutableListOf<Pair<String, String>>()
    private var asked: String? = null
    private lateinit var meetings: Meetings
    private val id = "a".repeat(32)

    @Before fun start() {
        val models = mockk<LocalSpeechModelStore>(relaxed = true)
        every { models.status } returns MutableStateFlow(emptyMap())
        every { models.isInstalled(any()) } returns false
        meetings = Meetings(context, scope, settings, models, mockk<LocalSpeechEngine>(relaxed = true)) { }
    }

    @After fun end() = scope.cancel()

    private fun example(state: MeetingState = MeetingState.DONE, sound: Boolean = true) {
        meetings.files.save(Meeting(id, "Release planning", 1_700_000_000_000, 95_000, state, people = listOf(Person(1, "Dana", heard = true), Person(2)), marks = listOf(9_000), writtenBy = "Parakeet",
            turns = listOf(Turn(0, 6_000, 1, "Hi everyone, I'm Dana. Let's go through the open points for Friday."), Turn(7_000, 12_000, 2, "The cooper netties cluster still needs its update, and Donna wanted to look at it."), Turn(13_000, 20_000, 1, "Then Donna can do that until Thursday."))))
        if (sound) WavWriter(meetings.files.wav(id)).use { it.write(ShortArray(16_000), 16_000) }
    }

    private fun settle() = compose.waitForIdle()

    private fun show() {
        val tools = MeetingTools(settings, { if (it.equals("groq", true)) "k" else null }, { new -> settings.value = settings.value.copy(configs = settings.value.configs.filterNot { it.id == new.id } + new) },
            { settings.value = settings.value.copy(inputDevice = it) }, { null }, { _, text -> asked = text }, { name, _, content -> shared += name to ((content as? MeetingShare.Text)?.text ?: "sound") })
        compose.setContent {
            MaterialTheme(darkColorScheme()) { Surface(Modifier.fillMaxSize()) { MeetingScreens(meetings, tools) {} } }
        }
        settle()
    }

    private fun tap(text: String) { val node = compose.onAllNodesWithText(text).onLast(); if (compose.onAllNodes(hasText(text) and hasAnyAncestor(hasScrollAction())).fetchSemanticsNodes().isNotEmpty()) runCatching { node.performScrollTo() }; settle(); node.performClick(); settle() }
    /** The screen of the test is small, so a button of a dialog can be outside of it. */
    private fun press(text: String) { compose.onNodeWithText(text).assertIsEnabled().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); settle() }
    private fun menu(text: String) { compose.onNodeWithContentDescription("More").performClick(); settle(); compose.onNodeWithText(text).performClick(); settle() }

    @Test fun nothingYetAsksForAgreementFirst() {
        show()
        compose.onNodeWithText("First choose what writes it down").assertExists()
        tap("Record a meeting")
        compose.onNodeWithText("Does everyone know?").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        settle()
        assertFalse(meetings.options.value.told)
        assertNull(meetings.recording.value)
    }

    @Test fun namesAndWordsCanBeCorrected() {
        example()
        show()
        tap("Release planning")
        compose.onNodeWithText("Speaker 2").performClick()
        settle()
        compose.onNode(hasSetTextAction()).performTextInput("Kim")
        compose.onNodeWithText("Save").performClick()
        settle()
        assertEquals("Kim", meetings.files.find(id)!!.people[1].name)

        compose.onNodeWithText("cooper netties", substring = true).performTouchInput { longClick() }
        settle()
        compose.onNode(hasSetTextAction()).performTextClearance()
        compose.onNode(hasSetTextAction()).performTextInput("The Kubernetes cluster still needs its update, and Danny wanted to look at it.")
        compose.onNodeWithText("Save").performClick()
        settle()
        assertEquals(listOf(Fix("cooper netties", "Kubernetes"), Fix("Donna", "Danny")), meetings.words.value)
        assertEquals("the same mistake further down", "Then Danny can do that until Thursday.", meetings.files.find(id)!!.turns[2].text)

        // This passage was somebody new.
        compose.onAllNodesWithText("Dana").onLast().performClick()
        settle()
        tap("Someone new")
        compose.onNodeWithText("Save").performClick()
        settle()
        assertEquals(3, meetings.files.find(id)!!.turns[2].person)
        assertEquals(1, meetings.files.find(id)!!.corrections.size)
        // And now the same as somebody else.
        compose.onNodeWithText("Speaker 3").performClick()
        settle()
        tap("Kim")
        compose.onNodeWithText("Everything Speaker 3 said").assertExists()
        compose.onNodeWithText("Save").performClick()
        settle()
        assertEquals(listOf(1, 2, 2), meetings.files.find(id)!!.turns.map { it.person })
    }

    @Test fun sharingAskingAndSearching() {
        example()
        show()
        tap("Release planning")
        menu("Share as subtitles"); menu("Share as text"); menu("Share as Markdown"); menu("Share the sound")
        assertEquals(listOf("Release planning.srt", "Release planning.txt", "Release planning.md", "Release planning.wav"), shared.map { it.first })
        tap("Ask your AI about it")
        assertTrue(asked!!.startsWith("# Release planning") && "**Speaker 2 [0:07]**" in asked!!)
        compose.onNodeWithContentDescription("Search the text").performClick()
        settle()
        compose.onNode(hasSetTextAction()).performTextInput("thursday")
        settle()
        compose.onNodeWithText("cooper netties", substring = true).assertDoesNotExist()
        compose.onNodeWithText("until Thursday", substring = true).assertExists()
    }

    @Test fun deletingAndKeeping() {
        example()
        show()
        tap("Release planning")
        menu("Never delete by itself")
        assertTrue(meetings.files.find(id)!!.keep)
        menu("Delete the sound")
        compose.onNodeWithText("Delete").performClick()
        settle()
        assertNull(meetings.files.sound(id))
        assertNotNull(meetings.files.find(id))
        tap("Release planning")
        menu("Delete")
        compose.onNodeWithText("Delete").performClick()
        settle()
        compose.waitUntil(5_000) { meetings.files.find(id) == null }
        assertFalse(meetings.files.folder(id).exists())
    }

    @Test fun choosingAService() {
        show()
        tap("Meeting options")
        tap("Show all services")
        tap("Groq")
        // The saved key is enough.
        press("Use this")
        settle()
        val config = settings.value.configs.single()
        assertEquals(listOf("whisper-large-v3", "k", "groq"), listOf(config.model, config.apiKey, config.presetId))
        assertEquals(config.id, meetings.recognizer()?.id)
        assertTrue(meetings.ready(meetings.recognizer()))
        // The same choice again does not add a second entry.
        tap("Groq"); press("Use this"); settle()
        assertEquals(1, settings.value.configs.size)
        tap("Your own server")
        val fields = compose.onAllNodes(hasSetTextAction())
        fields.onFirst().performTextInput("http://192.168.1.4:8000/v1")
        press("Use this")
        settle()
        assertEquals("http://192.168.1.4:8000/v1", meetings.recognizer()?.baseUrl)
    }

    @Test fun switchesAndCleanup() {
        example()
        show()
        tap("Meeting options")
        tap("Write along while recording"); tap("Learn from corrections"); tap("Keep the sound")
        meetings.options.value.let { assertFalse(it.live || it.learn || it.keepSound) }
        tap("Delete after"); tap("7 days")
        compose.onNodeWithText("This deletes the sound of 1 meeting now. The text stays.").assertExists()
        compose.onNodeWithText("Cancel").performClick(); settle()
        assertEquals("nothing without a yes", Cleanup(), meetings.options.value.cleanup)
        assertNotNull(meetings.files.sound(id))
        tap("Delete after"); tap("7 days"); compose.onNodeWithText("Delete").performClick(); settle()
        assertNull(meetings.files.sound(id))
        assertEquals(7, meetings.options.value.cleanup.days)
        tap("Delete the text too")
        compose.onNodeWithText("This deletes 1 meeting now, with its sound and text.").assertExists()
        // The choices are there after a restart.
        assertEquals(7, Meetings(context, scope, settings, meetings.models, meetings.engine) { }.options.value.cleanup.days)
        tap("Cancel"); tap("Microphone Input"); tap("Phone Microphone")
        assertEquals("builtin", settings.value.inputDevice)
    }

    @Test fun whatWritesAlongDoesNotChange() {
        val own = SpeechRecognitionConfig(name = "Own", type = SpeechEngineType.LOCAL)
        val online = SpeechRecognitionConfig(name = "Online", type = SpeechEngineType.CLOUD, baseUrl = "https://api.example.com")
        settings.value = SpeechRecognitionSettings(configs = listOf(own, online), activeId = online.id)
        assertEquals(online.id, meetings.recognizerFor(id)?.id)
        meetings.agree(id, own.id)
        assertEquals(own.id, meetings.recognizerFor(id)?.id)
        settings.value = SpeechRecognitionSettings(configs = listOf(online), activeId = online.id)
        assertNull("nobody agreed to that one", meetings.recognizerFor(id))
    }

    @Test fun aFailureCanBeTriedAgain() {
        example()
        meetings.files.change(id) { it.copy(state = MeetingState.FAILED, problem = "No network", turns = emptyList()) }
        settings.value = SpeechRecognitionSettings(configs = listOf(SpeechRecognitionConfig(name = "Own", type = SpeechEngineType.CLOUD, baseUrl = "")))
        show()
        tap("Release planning")
        compose.onNodeWithText("No network", substring = true).assertExists()
        // Without something that can write, this opens the options.
        compose.onNodeWithText("Write it down").performClick()
        settle()
        compose.onNodeWithText("Your own server").assertExists()
    }
}
