package com.newoether.agora.phone

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Rect
import com.newoether.agora.assistant.AppSender
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PhoneNavigatorTest {
    private fun node(
        text: String, left: Int, top: Int, right: Int, bottom: Int, role: String = "TextView", parent: Int = -1,
        click: Boolean = false, edit: Boolean = false, check: Boolean? = null, focused: Boolean = false, enabled: Boolean = true,
        scroll: String = "", id: String = "", hint: String = "", description: String = "",
    ) = PhoneNode(0, Rect(left, top, right, bottom), text, role, enabled, false, edit, false, parent, click, false,
        check != null, check == true, focused, scroll, id, description, hint)

    /** A small messenger: a list of chats that scrolls, and a chat with a field and a Send button without a label. */
    private inner class Phone : PhoneDevice {
        var screen = "home"
        var draft = ""
        var focused = false
        var keyboard = false
        var wifi = false
        var scrolled = 0
        var broken = false
        var closesAfterSending = false
        val sent = mutableListOf<String>()
        val done = mutableListOf<String>()

        fun nodesNow(): List<PhoneNode> = when (screen) {
            "chats" -> listOf(node("", 0, 200, 1000, 1900, "RecyclerView", scroll = if (scrolled < 2) "down" else "up")) +
                (0 until 4).flatMap { row ->
                    val top = 200 + row * 200
                    listOf(
                        node("", 0, top, 1000, top + 200, "ViewGroup", parent = 0, click = true),
                        node(CHATS[scrolled * 4 + row], 100, top, 900, top + 80, parent = 1 + row * 3),
                        node("Hello", 100, top + 100, 900, top + 180, parent = 1 + row * 3),
                    )
                }
            "chat" -> listOf(
                node(draft.ifEmpty { "Message" }, 0, 1700, 800, 1800, "EditText", click = true, edit = true, focused = focused, hint = "Message"),
                node("", 820, 1700, 1000, 1800, "ImageButton", click = true, id = "btn_send"),
            )
            "settings" -> listOf(
                node("", 0, 200, 1000, 400, "LinearLayout", click = true),
                node("Wi-Fi", 50, 220, 600, 300, parent = 0),
                node("", 800, 220, 950, 380, "Switch", parent = 0, check = wifi),
            )
            else -> listOf(node("Desktop", 0, 0, 1000, 100))
        }

        override suspend fun foreground() = if (screen == "home") "launcher" else if (screen == "settings") "set" else "chat"
        override suspend fun screenshot(): Bitmap = mockk()
        override suspend fun nodes() = nodesNow()
        override suspend fun view() = PhoneView(nodesNow(), if (keyboard) 1200 else null, foreground())
        override suspend fun tap(x: Int, y: Int, durationMs: Long) {
            done += "tap"
            val hit = nodesNow().withIndex().filter { (_, it) -> (it.clickable || it.editable) && it.bounds.contains(x, y) }.lastOrNull()
            when {
                screen == "chats" && hit != null -> screen = "chat"
                screen == "chat" && hit?.value?.editable == true -> focused = true
                screen == "chat" && hit != null && !broken -> { sent += draft; if (closesAfterSending) screen = "home" else draft = "" }
                screen == "settings" && hit != null -> wifi = !wifi
            }
        }
        override suspend fun swipe(x: Int, y: Int, endX: Int, endY: Int, durationMs: Long) {
            done += "swipe"
            if (screen == "chats" && endY < y && scrolled < 2) scrolled++
        }
        override suspend fun type(text: String) { check(focused); draft = text }
        override suspend fun key(key: String) { done += key; if (key == "back" && keyboard) keyboard = false else if (key == "home") screen = "home" }
        override suspend fun launch(packageName: String) { screen = if (packageName == "chat") "chats" else "settings" }
        override suspend fun apps() = listOf(PhoneApp("chat", "Chatter"), PhoneApp("set", "Settings"), PhoneApp("bank", "Bank"))
        override fun dimensions() = Triple(1000, 2000, 0)
    }

    private val phone = Phone()
    private fun navigator(shown: List<PhoneElement> = emptyList()) =
        PhoneNavigator(phone, {}, {}, { it != "bank" }, shown = shown)

    private suspend fun run(vararg steps: PhoneStep): List<String> {
        val navigator = navigator()
        return steps.mapNotNull { navigator.run(it) }
    }

    private suspend fun failure(step: PhoneStep, shown: List<PhoneElement> = emptyList()): PhoneFailure = try {
        navigator(shown).run(step)
        throw AssertionError("$step worked")
    } catch (failed: PhoneFailure) { failed }

    @Test
    fun aWholeMessageTakesOneCall() = runTest {
        run(
            PhoneStep("open", "chatter"), PhoneStep("tap", "Anna Berg"),
            PhoneStep("type", "message", "On my way"), PhoneStep("tap", "send"),
        )
        assertEquals(listOf("On my way"), phone.sent)
    }

    @Test
    fun scrollingGoesOnUntilTheTargetIsThere() = runTest {
        run(PhoneStep("open", "Chatter"), PhoneStep("scroll", "Zoe"), PhoneStep("tap", "Zoe"))
        assertEquals(2, phone.scrolled)
        assertEquals("chat", phone.screen)
        phone.screen = "chats"
        assertEquals("not_found", failure(PhoneStep("scroll", "Nobody")).code)
    }

    @Test
    fun itNeverGuesses() = runTest {
        phone.screen = "chats"
        val several = failure(PhoneStep("tap", "Hello"))
        assertEquals("several_match", several.code)
        assertTrue(several.message.orEmpty(), several.message.orEmpty().contains("#"))
        assertTrue(phone.done.isEmpty())
        assertEquals("chats", phone.screen)
        assertEquals("app_unavailable", failure(PhoneStep("open", "Chess")).code)
        assertEquals("app_blocked", failure(PhoneStep("open", "Bank")).code)
    }

    @Test
    fun aNumberOnlyMeansWhatWasShown() = runTest {
        phone.screen = "chats"
        val shown = navigator().look().elements
        val anna = shown.first { "Anna" in it.label }
        navigator(shown).run(PhoneStep("tap", "#${anna.number}"))
        assertEquals("chat", phone.screen)
        assertEquals("not_found", failure(PhoneStep("tap", "#${anna.number}"), shown).code)
        assertTrue(phone.sent.isEmpty())
    }

    @Test
    fun switchesAreOnlyPressedWhenNeeded() = runTest {
        phone.screen = "settings"
        assertEquals(listOf("Wi-Fi is on."), run(PhoneStep("turn_on", "Wi-Fi")))
        assertEquals(listOf("Wi-Fi was already on."), run(PhoneStep("turn_on", "wifi".let { "Wi-Fi" })))
        assertEquals(1, phone.done.count { it == "tap" })
        assertTrue(phone.wifi)
    }

    @Test
    fun aButtonBehindTheKeyboardIsFreedFirst() = runTest {
        phone.screen = "chat"
        phone.draft = "Hi"
        phone.keyboard = true
        run(PhoneStep("tap", "send"))
        assertEquals(listOf("back", "tap"), phone.done)
        assertEquals(listOf("Hi"), phone.sent)
    }

    @Test
    fun theScreenReadsLikeAList() = runTest {
        phone.screen = "chats"
        val text = navigator().look().text()
        assertTrue(text, text.startsWith("App: Chatter (chat)"))
        assertTrue(text, "item Anna Berg / Hello" in text)
        assertTrue(text, "scroll area (more: down)" in text)
        assertEquals(1, Regex("Anna").findAll(text).count())
        phone.screen = "chat"
        phone.draft = "Hi"
        assertTrue(navigator().look().text(), "field Message = Hi" in navigator().look().text())
        assertTrue("button (send)" in navigator().look().text())
        assertTrue("Nothing here fits" in navigator().look().text("moon"))
        phone.screen = "settings"
        assertTrue(navigator().look().text(), "item Wi-Fi: off" in navigator().look().text())
    }

    @Test
    fun stepsAreCheckedBeforeAnythingHappens() {
        fun read(text: String) = PhoneStep.read(Json.parseToJsonElement("""{"steps":$text}""").jsonObject["steps"])
        assertEquals(PhoneStep("tap", "7"), read("""[{"action":"Tap","target":7}]""").single())
        assertEquals("back", read("""[{"action":"key","target":"back"}]""").single().action)
        for (wrong in listOf("[]", "{}", """["tap"]""", """[{"action":"tap"}]""", """[{"action":"type","target":"x"}]""", """[{"action":"dance"}]""",
            """[{"action":"scroll","direction":"in"}]""")) {
            assertEquals(wrong, "bad_arguments", assertThrows(PhoneFailure::class.java) { read(wrong) }.code)
        }
    }

    @Test
    fun aTapAvoidsTheButtonInside() {
        val row = PhoneElement(1, node("Row", 0, 0, 800, 100, click = true), "item", "Row")
        val inside = PhoneElement(2, node("Delete", 300, 0, 500, 100, click = true), "button", "Delete")
        val (x, _) = phoneTapPoint(row, listOf(row, inside), null)
        assertFalse(x in 300 until 500)
        val (_, y) = phoneTapPoint(PhoneElement(1, node("Tall", 0, 0, 100, 1000, click = true), "item", "Tall"), emptyList(), 200)
        assertTrue(y < 200)
    }

    @Test
    fun aViewSurvivesTheWayFromTheOtherProcess() {
        phone.screen = "chat"
        val view = PhoneView(phone.nodesNow(), 1200, "chat")
        assertEquals(view.copy(nodes = view.nodes.mapIndexed { index, it -> it.copy(index = index) }).toString().length,
            decodePhoneView(encodePhoneView(view.copy(nodes = view.nodes.mapIndexed { index, it -> it.copy(index = index) }))).toString().length)
        assertNull(decodePhoneView(encodePhoneView(PhoneView(emptyList()))).keyboardTop)
    }

    @Test
    fun theSenderPressesSendOnlyOnTheRightText() = runTest {
        val sender = PhoneAppSender { phone }
        phone.screen = "chat"
        phone.draft = "Hi there"
        assertEquals(AppSender.Result.SENT, sender.send("chat", "Hi there", filled = true))
        assertEquals(AppSender.Result.SENT, sender.send("chat", "Second", filled = false))
        assertEquals(listOf("Hi there", "Second"), phone.sent)

        phone.draft = "Something else"
        assertEquals(AppSender.Result.NOT_SENT, sender.send("chat", "Hi there", filled = true))
        phone.draft = "Hi there"
        assertEquals(AppSender.Result.NOT_SENT, sender.send("other.app", "Hi there", filled = true))
        phone.broken = true
        assertEquals(AppSender.Result.UNCLEAR, sender.send("chat", "Hi there", filled = true))
        assertEquals(2, phone.sent.size)
        phone.broken = false
        phone.closesAfterSending = true
        assertEquals(AppSender.Result.SENT, sender.send("chat", "Hi there", filled = true))
        assertEquals(AppSender.Result.UNAVAILABLE, PhoneAppSender { null }.send("chat", "Hi", filled = true))
    }

    @Test
    fun aMessageGoesOutOnTheBackgroundScreenAndClosesIt() = runTest {
        var closed = 0
        val intent = android.content.Intent("android.intent.action.VIEW", android.net.Uri.parse("https://wa.me/1?text=x"))
        val sender = PhoneAppSender(behind = { _, _ -> phone to { closed++; Unit } }) { null }
        phone.screen = "chat"
        phone.draft = "Hi there"
        assertEquals(AppSender.Result.SENT, sender.hidden(intent, "chat", "Hi there", filled = true))
        phone.draft = "Something else"
        assertEquals(AppSender.Result.NOT_SENT, sender.hidden(intent, "chat", "Hi there", filled = true))
        assertEquals(2, closed)
        assertEquals(AppSender.Result.UNAVAILABLE, PhoneAppSender { phone }.hidden(intent, "chat", "Hi there", filled = true))
        val quoted = VirtualPhoneDevice.intentArguments(intent.putExtra("sms_body", "it's; reboot"), "com.whatsapp")
        assertEquals("-a 'android.intent.action.VIEW' -d 'https://wa.me/1?text=x' --es 'sms_body' 'it'\\''s; reboot' -p 'com.whatsapp'", quoted)
    }

    private companion object {
        val CHATS = listOf("Anna Berg", "Ben", "Cleo", "Dan", "Emil", "Finn", "Gina", "Hugo", "Ida", "Jon", "Kim", "Zoe")
    }
}
