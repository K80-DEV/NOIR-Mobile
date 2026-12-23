package com.newoether.agora.assistant

import android.view.View
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import com.newoether.agora.AgoraApplication
import com.newoether.agora.api.LocalModelRuntime
import com.newoether.agora.data.local.NewChatPersistEntity
import com.newoether.agora.service.AppForegroundTracker
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowVoiceInteractionSession

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35], application = AgoraApplication::class,
    // Robolectric then skips the loading of native libraries there.
    instrumentedPackages = ["com.newoether.agora.api"],
)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class AssistantSessionTest {
    @After
    fun tearDown() = unmockkObject(LocalModelRuntime)

    @Test
    fun thePanelOpensInAWindowWithoutAnActivity() {
        val app = RuntimeEnvironment.getApplication() as AgoraApplication
        runBlocking {
            // There are no native libraries here, so the first start of the app fails.
            mockkObject(LocalModelRuntime)
            every { LocalModelRuntime.initialize(any()) } just Runs
            app.awaitDatabaseStartup()
            app.applicationInfo.nativeLibraryDir = app.cacheDir.path
            app.clearIncompatibleDatabase()
            assertNotNull(app.awaitContainer())
            app.requireContainer().conversationRepository
                .upsertNewChatPersist(NewChatPersistEntity(draftText = "unsent"))
        }
        WorkManager.initialize(app, Configuration.Builder().build())
        val service = Robolectric.buildService(NoirAssistantSessionService::class.java).create().get()
        val session = service.onNewSession(null) as AssistantPanelSession
        val shadow = Shadow.extract<ShadowVoiceInteractionSession>(session)
        shadow.create()
        val content: View = session.onCreateContentView()
        assertNotNull(content.findViewTreeLifecycleOwner())
        assertNotNull(content.findViewTreeSavedStateRegistryOwner())
        session.setContentView(content)
        session.onShow(null, 0)
        // The app's own settings are still being read in the background.
        val limit = System.nanoTime() + 20_000_000_000
        while (session.shownStatus == AssistantStatus.STARTING && System.nanoTime() < limit) {
            ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
            Thread.sleep(10)
        }
        // No microphone permission: the panel waits for a typed question.
        assertEquals(AssistantStatus.READY, session.shownStatus)
        session.onSend("hello")
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        val conversations = app.requireContainer().conversationRepository
        assertEquals("unsent", runBlocking { conversations.getNewChatPersist() }?.draftText)
        session.onHandleScreenshot(null)
        AssistantPanelSession.makeRoom()
        ShadowLooper.idleMainLooper()
        session.onHide()
        session.onDestroy()
        assertNull(AppForegroundTracker.assistantConversation)
    }

    @Test
    fun withoutTheRoleThePanelCannotOpen() {
        assertFalse(NoirAssistantService.open())
        val launched = Robolectric.buildActivity(AssistActivity::class.java).create().get()
        assertEquals(
            com.newoether.agora.MainActivity::class.java.name,
            org.robolectric.Shadows.shadowOf(launched).nextStartedActivity.component?.className,
        )
    }
}
