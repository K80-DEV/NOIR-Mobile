package com.newoether.agora.assistant

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.speech.RecognitionService
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.data.repository.SettingsRepository
import com.newoether.agora.ui.settings.SettingsAssistantPage
import com.newoether.agora.phone.PhoneUseSettings
import com.newoether.agora.speech.VoiceSpectrumAnalyzer
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w400dp-h2000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AssistantPanelTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temp = TemporaryFolder()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val calls = mutableListOf<String>()
    private var state by mutableStateOf(AssistantPanelState(AssistantStatus.READY))

    private val actions = object : AssistantPanelActions {
        override fun onClose() { calls += "close" }
        override fun onMicrophone() { calls += "microphone" }
        override fun onTyping(text: String) = Unit
        override fun onSend(text: String) { calls += "send $text" }
        override fun onStop() { calls += "stop" }
        override fun onAnswer(question: AssistantQuestion, choices: List<Int>) { calls += "answer $choices" }
        override fun onScreen() { calls += "screen" }
        override fun onNewChat() { calls += "new" }
        override fun onOpenApp() { calls += "app" }
        override fun onSetup() { calls += "setup" }
        override fun onLink(address: String) { calls += address }
    }

    private fun show() = compose.setContent {
        MaterialTheme { AssistantPanel(state, null, "Mara", actions) }
    }

    @Test
    fun theButtonFollowsWhatIsPossible() {
        show()
        compose.onNodeWithText("Mara").assertIsDisplayed()
        compose.onNodeWithText("Tap to talk").assertIsDisplayed()
        compose.onNodeWithContentDescription("Talk").performClick()
        compose.onNodeWithText("Type or talk").performTextInput(" hello ")
        compose.onNodeWithContentDescription("Send").performClick()
        compose.onNodeWithContentDescription("Talk").assertIsDisplayed()
        compose.runOnIdle { state = AssistantPanelState(AssistantStatus.THINKING, canStop = true) }
        compose.onNodeWithContentDescription("Stop").performClick()
        compose.onNodeWithContentDescription("New Chat").performClick()
        compose.onNodeWithContentDescription("Open in the app").performClick()
        compose.onNodeWithContentDescription("Assistant setup").performClick()
        compose.runOnIdle { assertEquals(listOf("microphone", "send hello", "stop", "new", "app", "setup"), calls) }
    }

    @Test
    fun theAnswerIsShownAndTheCardDoesNotClose() {
        state = AssistantPanelState(
            AssistantStatus.LISTENING, microphoneOn = true, screenAvailable = true, screenAttached = true,
            bars = List(VoiceSpectrumAnalyzer.DEFAULT_BAR_COUNT) { 0.5f },
            exchange = AssistantExchange("How far is the moon?", "About **384,400 km**."),
        )
        show()
        compose.onNodeWithText("About 384,400 km.").assertIsDisplayed().performClick()
        compose.onNodeWithText("Listening").assertIsDisplayed()
        compose.onNodeWithText("Screen goes with your next question").performClick()
        compose.onNodeWithTag(ASSISTANT_OUTSIDE).performTouchInput { click(Offset(20f, 20f)) }
        compose.runOnIdle { assertEquals(listOf("screen", "close"), calls) }
    }

    @Test
    fun aQuestionIsAnsweredInThePanel() {
        val ask = AssistantQuestion(1, AssistantQuestion.Kind.CONFIRM, "Call Anna?", listOf("Call", "Don't"))
        state = AssistantPanelState(AssistantStatus.THINKING, canStop = true, question = ask)
        show()
        compose.onNodeWithText("Call Anna?").assertIsDisplayed()
        compose.onNodeWithText("Don't").performClick()
        compose.runOnIdle {
            state = state.copy(question = AssistantQuestion(2, AssistantQuestion.Kind.OPEN, "Which?", listOf("A", "B", "C"), several = true))
        }
        compose.onNodeWithText("C").performClick()
        compose.onNodeWithText("A").performClick()
        compose.onNodeWithText("Send").performClick()
        compose.runOnIdle { assertEquals(listOf("answer [1]", "answer [0, 2]"), calls) }
    }

    @Test
    fun aLockedPhoneShowsNoChat() {
        state = AssistantPanelState(AssistantStatus.LOCKED, exchange = AssistantExchange("private", "secret"))
        show()
        compose.onNodeWithText("Unlock your phone first", substring = true).assertIsDisplayed()
        for (hidden in listOf("private", "secret", "Type or talk")) compose.onNodeWithText(hidden).assertDoesNotExist()
    }

    @Test
    fun switchesAreStoredAndListenStartsOff() = runBlocking {
        val scope = CoroutineScope(Dispatchers.IO + Job())
        try {
            val file = temp.newFile("assistant.preferences_pb").apply { delete() }
            val preferences = AssistantPreferences(PreferenceDataStoreFactory.create(scope = scope) { file }, scope)
            val first = preferences.settings.first { it.loaded }
            assertTrue(AssistantOption.LISTEN in first && AssistantOption.ACTIONS in first)
            assertFalse(AssistantOption.LOCKED in first || AssistantOption.BACKGROUND in first)
            val settings = mockk<SettingsRepository>(relaxed = true) {
                every { enabledModels } returns MutableStateFlow(setOf("OpenAI:small"))
                every { modelAliases } returns MutableStateFlow(emptyMap())
                every { showDocumentationFab } returns MutableStateFlow(false)
                every { customProviders } returns MutableStateFlow(emptyList())
                every { phoneUse } returns MutableStateFlow(PhoneUseSettings())
            }
            assertFalse(AssistantOption.ASK in first)
            var back: androidx.activity.OnBackPressedDispatcherOwner? = null
            compose.setContent { back = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current; MaterialTheme { SettingsAssistantPage(preferences, settings) {} } }
            compose.onNodeWithText("Digital assistant").assertExists()
            compose.onNodeWithText("Listen for the name").assertDoesNotExist()
            compose.onNodeWithText("Setup").performClick()
            compose.onNodeWithText("Digital assistant").assertExists()
            compose.onNodeWithText("Contacts (optional)").assertExists()
            compose.runOnUiThread { checkNotNull(back).onBackPressedDispatcher.onBackPressed() }
            compose.onNodeWithText("Behavior").performClick()
            compose.onNodeWithText("Contacts (optional)").assertDoesNotExist()
            compose.onNodeWithText("Same as the app", substring = true).assertExists()
            compose.onNodeWithText("Use on the lock screen").performScrollTo().performClick()
            assertTrue(AssistantOption.LOCKED in withTimeout(10_000) { preferences.settings.first { AssistantOption.LOCKED in it } })
            preferences.setModel("OpenAI:gone")
            compose.waitUntil(5_000) {
                runCatching { compose.onNodeWithText("No longer available", substring = true).assertExists() }.isSuccess
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun theScreenIsSentOncePerChoiceAndOnlyWhenAllowed() {
        val screen = AssistantScreen()
        assertNull(screen.takeFor("what is on my screen", whenAsked = true))
        screen.set(Bitmap.createBitmap(2000, 3000, Bitmap.Config.ARGB_8888))
        assertNull(screen.takeFor("what is on my screen", whenAsked = false))
        assertNull(screen.takeFor("set a timer", whenAsked = true))
        assertNotNull(screen.takeFor("what is on my screen", whenAsked = true))
        screen.attached = true
        val jpeg = checkNotNull(screen.takeFor("set a timer", whenAsked = false))
        val size = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        assertEquals(1568, size.height)
        assertNull(screen.takeFor("set a timer", whenAsked = false))
    }

    @Test
    fun androidFindsTheAssistantAndOnlyAndroidMayBindIt() {
        val packages = app.packageManager
        val service = packages.getServiceInfo(
            ComponentName(app, NoirAssistantService::class.java), PackageManager.GET_META_DATA,
        )
        assertEquals("android.permission.BIND_VOICE_INTERACTION", service.permission)
        val named = mutableMapOf<String, String>()
        service.loadXmlMetaData(packages, "android.voice_interaction").use { xml ->
            while (xml.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                for (i in 0 until xml.attributeCount) named[xml.getAttributeName(i)] = xml.getAttributeValue(i)
            }
        }
        val session = packages.getServiceInfo(ComponentName(app, named.getValue("sessionService")), 0)
        assertEquals("android.permission.BIND_VOICE_INTERACTION", session.permission)
        val relay = packages.getServiceInfo(ComponentName(app, named.getValue("recognitionService")), 0)
        assertEquals("android.permission.RECORD_AUDIO", relay.permission)
        assertTrue(packages.getActivityInfo(ComponentName(app, named.getValue("settingsActivity")), 0).exported)
        assertNotNull(packages.resolveActivity(Intent(Intent.ACTION_ASSIST).setPackage(app.packageName), 0))
        assertNull(RelayRecognitionService.installedRecognizer(app))
        assertEquals(1, packages.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0).size)
    }
}
