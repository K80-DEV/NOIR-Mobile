package com.newoether.agora.ui.chat

import android.app.NotificationManager
import android.content.Context
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.automation.LongTask
import com.newoether.agora.automation.LongTaskWait
import com.newoether.agora.automation.LongTasks
import com.newoether.agora.automation.LoopManager
import com.newoether.agora.data.local.LoopEntity
import com.newoether.agora.presentation.advancedMaxTokensPresets
import com.newoether.agora.service.LongTaskNotifier
import com.newoether.agora.ui.chat.bottombar.LoopStatusBackdrop
import com.newoether.agora.ui.components.OwnNumberButton
import com.newoether.agora.viewmodel.LoopControls
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class LongTaskScreenTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun loop(active: Boolean) = LoopEntity(
        conversationId = "chat", intervalMs = 0, prompt = "x", nextFireAt = 0, active = active,
        cycleCount = 3, maxCycles = 50,
    )

    private fun task(waits: LongTaskWait?, why: String = "") =
        LongTask(conversationId = "chat", goal = "Sort the photos", started = 0, ends = 0, steps = 50, hours = 24, waits = waits, why = why)

    @Test
    fun `the dialog starts only with a task and possible limits`() {
        var started: Triple<String, Int, Int>? = null
        compose.setContent { LongTaskDialog(onStart = { goal, steps, hours -> started = Triple(goal, steps, hours) }, onDismiss = {}) }
        compose.onNodeWithText("Start").assertIsNotEnabled()
        compose.onNodeWithText("Task").performTextInput("Sort")
        compose.onNodeWithText("Start").assertIsEnabled()
        compose.onNodeWithText("Start").performClick()
        assertEquals(Triple("Sort", 0, 0), started)
        compose.onNodeWithText("Steps").performTextReplacement("1001")
        compose.onNodeWithText("Start").assertIsNotEnabled()
        compose.onNodeWithText("Steps").performTextReplacement("80")
        compose.onNodeWithText("Start").performClick()
        assertEquals(Triple("Sort", 80, 0), started)
    }

    @Test
    fun `the bar says why it waits and offers to go on`() {
        var wentOn = 0
        compose.setContent {
            LoopStatusBackdrop(loop(false), false, onStop = {}, longTask = task(LongTaskWait.BLOCKED, "I need the PIN."), onGoOn = { wentOn++ })
        }
        compose.onNodeWithText("I need the PIN.").assertExists()
        compose.onNodeWithContentDescription("Stop long task").assertExists()
        compose.onNodeWithText("Go on").performClick()
        assertEquals(1, wentOn)
    }

    @Test
    fun `the bar shows the step while it works`() {
        compose.setContent { LoopStatusBackdrop(loop(true), true, onStop = {}, longTask = task(null)) }
        compose.onNodeWithText("Step 3/50", substring = true).assertExists()
        compose.onNodeWithText("Go on").assertDoesNotExist()
    }

    @Test
    fun `any number of tokens can be typed`() {
        var chosen = 0
        compose.setContent { OwnNumberButton("Max Output Tokens", 4096) { chosen = it } }
        compose.onNodeWithText("Own number\u2026").performClick()
        compose.onNodeWithText("4096").performTextReplacement("0")
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("0").performTextReplacement("700000")
        compose.onNodeWithText("Save").performClick()
        assertEquals(700_000, chosen)
        assertEquals(1_048_576, advancedMaxTokensPresets.last())
    }

    @Test
    fun `a new chat is opened first and stopping ends the running step`() {
        val current = MutableStateFlow<String?>(null)
        val running = MutableStateFlow(setOf("new"))
        val tasks = LongTasks(java.io.File(context.cacheDir, "long.json"), { 0L }) { _, _ -> }
        val loops = mockk<LoopManager>(relaxed = true) {
            every { longTasks } returns tasks
            every { runningConversationIds } returns running
            every { getLoop(any()) } returns flowOf(null)
            coEvery { startLong(any(), any(), any(), any(), any()) } returns LoopManager.LongStart.STARTED
            coEvery { continueLong(any()) } returns LoopManager.LongStart.TOO_MANY
        }
        val told = mutableListOf<LoopManager.LongStart>()
        val titles = mutableListOf<String>()
        var stopped = 0
        val controls = LoopControls(
            loops, current, CoroutineScope(Dispatchers.Unconfined),
            openNewChat = { titles += it; "new".also { id -> current.value = id } }, stopGeneration = { stopped++ }, tell = { told += it },
        )
        controls.startLong("  Sort the photos\nby year ", 10, 2)
        assertEquals(listOf("Sort the photos"), titles)
        coVerify { loops.startLong("new", "Sort the photos\nby year", 10, 2, any()) }
        assertTrue(told.isEmpty())
        controls.goOn()
        assertEquals(listOf(LoopManager.LongStart.TOO_MANY), told)
        // A plain Loop only loses its timer.
        controls.stop()
        assertEquals(0, stopped)
        kotlinx.coroutines.runBlocking { tasks.open("new", "x", "", 50, 24) }
        controls.stop()
        assertEquals(1, stopped)
    }

    @Test
    fun `every reason and the end have a notification`() {
        val manager = context.getSystemService(NotificationManager::class.java)
        LongTaskWait.entries.forEach { assertTrue(LongTaskNotifier.waitText(context, task(it, "why")).isNotBlank()) }
        assertEquals("Paused: the model did not answer", LongTaskNotifier.waitText(context, task(LongTaskWait.MODEL)))
        LongTaskNotifier.post(context, task(null, "All sorted."), done = true)
        LongTaskNotifier.postFromServer(context, "s1", done = false, title = "Photos", text = "I need the PIN.")
        val shown = manager.activeNotifications.associate { it.tag to it.notification.extras }
        assertEquals("Long task finished", shown.getValue("chat").getString("android.title"))
        assertEquals("All sorted.", shown.getValue("chat").getCharSequence("android.text").toString())
        assertEquals("I need the PIN.", shown.getValue("server-s1").getCharSequence("android.text").toString())
    }
}
