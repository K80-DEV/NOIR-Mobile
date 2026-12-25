package com.newoether.agora.ui.group

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.R
import com.newoether.agora.group.AiState
import com.newoether.agora.group.GroupBrain
import com.newoether.agora.group.GroupChats
import com.newoether.agora.group.GroupInvite
import com.newoether.agora.group.GroupKind
import com.newoether.agora.group.GroupService
import com.newoether.agora.group.GroupSettings
import com.newoether.agora.group.GroupTurn
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w400dp-h860dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GroupPagesTest {
    @get:Rule val compose = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val folder: File = Files.createTempDirectory("pages").toFile()
    private var gate: String? = "?"
    private val brain = object : GroupBrain {
        override suspend fun answer(turn: GroupTurn): String {
            gate = turn.gate(GroupKind.WEB, "web_search", "query: ferry times on Sunday")
            return "The first ferry leaves at 8:10."
        }
    }

    // The clock of Robolectric stands still.
    private val chats = GroupChats(folder, scope, brain, { SystemClock.elapsedRealtime() }, { listOf("192.0.2.7") }, {}, { "x$it" }, { it.drop(1) })
    private val models = GroupModels(MutableStateFlow(setOf("OpenAI:gpt-x")), MutableStateFlow(emptyMap()), MutableStateFlow(emptyList())) { "You are helpful." }
    private val opened = MutableStateFlow<String?>(null)

    @After
    fun close() {
        chats.home.groups.value.keys.forEach(chats.home::delete)
        scope.cancel()
    }

    private fun text(id: Int, vararg values: Any) = app.getString(id, *values)
    private fun tap(id: Int, vararg values: Any) = compose.onAllNodesWithText(text(id, *values)).onFirst().performScrollTo().performClick()
    private fun fill(id: Int, value: String) = compose.onNode(hasSetTextAction() and hasText(text(id))).performScrollTo().performTextInput(value)
    private fun soon(what: () -> Boolean) = compose.waitUntil(15_000) { what() }
    private fun seen(value: String) = compose.onAllNodesWithText(value, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun shot(name: String) {
        val target = System.getenv("NOIR_SHOTS") ?: return
        compose.waitForIdle()
        val root = compose.onAllNodes(isRoot()).fetchSemanticsNodes().last().root as ViewRootForTest
        compose.runOnUiThread {
            val view = root.view.rootView
            val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(picture))
            File(target, "$name.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 90, it) }
        }
    }

    private fun pages() = compose.setContent {
        MaterialTheme(darkColorScheme()) { Surface { GroupScreens(chats, models, opened, {}, {}) } }
    }

    @Test
    fun `create a group, talk, allow a tool, invite and close`() {
        pages()
        shot("1-list")
        tap(R.string.group_create)
        fill(R.string.group_name, "Island trip")
        fill(R.string.group_your_name, "Kim")
        fill(R.string.group_ai_name, "Mara")
        tap(R.string.group_preset_help)
        shot("2-create")
        compose.onNode(hasText(text(R.string.group_create)) and hasClickAction()).performScrollTo().performClick()
        soon { chats.seats.value.isNotEmpty() && seen("Kim + Mara") }
        val seat = chats.seats.value.single()
        assertEquals(GroupSettings(web = true), seat.view.value.seat.settings)
        chats.turn(seat.id, true)
        compose.onNode(hasSetTextAction()).performTextInput("@Mara, when does the ferry go?")
        compose.onNodeWithContentDescription(text(R.string.send)).performClick()
        soon { seen("query: ferry times") }
        compose.mainClock.advanceTimeBy(1_000)
        shot("3-ask")
        compose.onNodeWithText(text(R.string.group_allow_once)).performClick()
        soon { seen("leaves at 8:10") }
        assertNull(gate)
        shot("4-chat")
        compose.onNodeWithContentDescription(text(R.string.group_settings)).performClick()
        shot("5-settings")
        tap(R.string.group_kind_all)
        assertTrue(seen("60 minutes at most"))
        shot("6-everything")
        compose.onNodeWithText("15 min").performClick()
        soon { seat.view.value.grants.any { it.kind == GroupKind.ALL } }
        tap(R.string.group_prompt_show)
        soon { seen("You are helpful.") }
        compose.onNodeWithText(text(R.string.ok)).performClick()
        tap(R.string.group_invite)
        shot("7-invite")
        compose.onNodeWithText(text(R.string.copy)).performClick()
        val clipboard = app.getSystemService(android.content.ClipboardManager::class.java)
        soon { clipboard.primaryClip != null }
        val invite = GroupInvite.read(clipboard.primaryClip!!.getItemAt(0).text.toString())!!
        assertEquals(listOf("192.0.2.7:${chats.port().port}") to "Island trip", invite.a to invite.t)
        assertTrue(clipboard.primaryClip!!.description.extras.getBoolean("android.content.extra.IS_SENSITIVE"))
        tap(R.string.group_port)
        shot("9-port")
        val before = chats.port().port
        tap(R.string.group_port_other)
        tap(R.string.save)
        soon { chats.port().port != before }
        tap(R.string.group_is_open)
        soon { !chats.home.anyOpen && seat.view.value.ai == AiState.OFF }
        tap(R.string.group_delete)
        compose.onAllNodes(hasText(text(R.string.group_delete)) and hasClickAction()).onLast().performClick()
        soon { chats.seats.value.isEmpty() && seen(text(R.string.group_join_desc)) }
        assertTrue(folder.listFiles()!!.all { it.name == "port" })
    }

    @Test
    fun `a link from outside only fills the form`() {
        pages()
        opened.value = GroupInvite(a = listOf("example.net:4711"), f = "ab".repeat(32), i = "cd".repeat(16), s = java.util.Base64.getEncoder().encodeToString(ByteArray(32)), t = "Friends").link()
        soon { seen("Friends") && seen("example.net:4711") }
        shot("8-join")
        assertTrue(chats.seats.value.isEmpty())
        opened.value = "noir://group/broken"
        soon { seen(text(R.string.group_link_wrong)) }
    }

    @Test
    fun `minutes until a time`() {
        assertEquals(30, minutesUntil(600, 630))
        assertEquals(20, minutesUntil(1430, 10))
        assertEquals(1440, minutesUntil(600, 600))
    }

    @Test
    fun `the notification asks, counts down and turns off`() {
        val id = runBlocking { chats.create("Island trip", "Kim", "Mara", false, GroupSettings(web = true)) }
        val seat = chats.find(id)!!
        chats.show(id)
        chats.hide(id)
        seat.start()
        seat.turn(true)
        GroupService.source = { chats }
        val service = Robolectric.buildService(GroupService::class.java, Intent(app, GroupService::class.java)).create().startCommand(0, 1)
        val manager = app.getSystemService(NotificationManager::class.java)
        val shown = shadowOf(manager)
        fun pass() = shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1_100))
        fun running() = shown.allNotifications.first { it.channelId == "group_running" }
        fun until(what: () -> Boolean) { val end = System.nanoTime() + 15_000_000_000; while (!what()) { check(System.nanoTime() < end); Thread.sleep(20); pass() } }
        until { running().extras.getString(Notification.EXTRA_TITLE) == text(R.string.group_notice_title) }
        assertEquals(listOf(R.string.group_set_offline, R.string.group_close).map { text(it) }, running().actions.map { it.title.toString() })
        assertFalse("Island" in running().publicVersion.extras.toString())
        runBlocking { seat.say("Mara?") }
        until { shown.allNotifications.any { it.channelId == "group_ask" } }
        val ask = shown.allNotifications.first { it.channelId == "group_ask" }
        assertEquals("query: ferry times on Sunday", ask.extras.getString(Notification.EXTRA_TEXT))
        assertEquals(Notification.VISIBILITY_SECRET, ask.visibility)
        assertTrue(ask.actions.all { it.isAuthenticationRequired })
        assertEquals(listOf(R.string.group_allow_once, R.string.group_refuse).map { text(it) }, ask.actions.map { it.title.toString() })
        seat.allow(GroupKind.WEB, 30)
        until { running().actions.size == 3 }
        service.get().onTaskRemoved(null)
        until { running().extras.getString(Notification.EXTRA_TITLE) == text(R.string.group_notice_leaving) }
        assertEquals(AiState.WAITS, seat.view.value.ai)
        repeat(60) { pass() }
        until { seat.view.value.ai == AiState.OFF }
        assertTrue(seat.view.value.grants.isEmpty())
        until { shown.allNotifications.none { it.channelId == "group_ask" } }
        assertEquals(text(R.string.group_notice_open), running().extras.getString(Notification.EXTRA_TITLE))
        // The group is still open for the guests. With the last group the service ends.
        chats.home.open(seat.view.value.seat.group, false)
        until { shadowOf(service.get()).isStoppedBySelf }
        service.destroy()
    }
}
