package com.newoether.agora.ui.fold

import android.view.KeyEvent
import androidx.compose.ui.unit.dp
import com.newoether.agora.data.FoldFeature
import com.newoether.agora.data.FoldSettings
import com.newoether.agora.ui.components.BookFold
import com.newoether.agora.ui.settings.faceFeatures
import com.newoether.agora.ui.settings.foldGroups
import com.newoether.agora.ui.settings.looksFeatures
import com.newoether.agora.ui.settings.needs
import com.newoether.agora.ui.settings.text
import com.newoether.agora.viewmodel.VoiceChatPhase
import com.newoether.agora.viewmodel.VoiceChatUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FoldLogicTest {
    private val hinge = Hinge(0, 500, 400, 500, vertical = false)
    private val open = FoldState(foldable = true, known = true, hinge = hinge)
    private val outside = FoldState(foldable = true, known = true)

    @Test
    fun `a fifth closed is bent and flat is not`() {
        assertTrue(isBent(144f, 20, before = false))
        assertFalse(isBent(150f, 20, before = false))
        assertFalse(isBent(180f, 20, before = true))
        assertTrue(isBent(90f, 50, before = false))
        assertFalse(isBent(120f, 50, before = false))
        // Shut is no way to hold it.
        assertFalse(isBent(10f, 20, before = true))
    }

    @Test
    fun `a shaking hand does not switch back and forth`() {
        assertFalse(isBent(147f, 20, before = false))
        assertTrue(isBent(147f, 20, before = true))
        assertFalse(isBent(151f, 20, before = true))
    }

    @Test
    fun `both parts on a table need some height`() {
        assertEquals(DeskFold(480.dp, 480.dp), deskFold(480.dp, 480.dp, 960.dp))
        assertNull(deskFold(150.dp, 150.dp, 960.dp))
        assertNull(deskFold(400.dp, 400.dp, 560.dp))
    }

    @Test
    fun `the outer screen is known by its size however it is turned`() {
        assertEquals(CoverKind.SMALL, coverKind(outside, 400.dp, 405.dp, split = false))
        assertEquals(CoverKind.SMALL, coverKind(outside, 405.dp, 400.dp, split = false))
        assertEquals(CoverKind.TALL, coverKind(outside, 410.dp, 920.dp, split = false))
        assertEquals(CoverKind.TALL, coverKind(outside, 920.dp, 410.dp, split = false))
        assertNull(coverKind(outside, 400.dp, 405.dp, split = true))
        assertNull(coverKind(open, 410.dp, 980.dp, split = false))
        assertNull(coverKind(FoldState(foldable = false, known = true), 400.dp, 405.dp, split = false))
        assertNull(coverKind(FoldState(foldable = true), 400.dp, 405.dp, split = false))
    }

    @Test
    fun `two panes fit an open fold, a turned flip and a tablet but not a turned phone`() {
        assertTrue(panesFit(852.dp, 883.dp, foldable = true))
        assertTrue(panesFit(980.dp, 411.dp, foldable = true))
        assertTrue(panesFit(1280.dp, 800.dp, foldable = false))
        assertFalse(panesFit(900.dp, 400.dp, foldable = false))
        assertFalse(panesFit(410.dp, 920.dp, foldable = true))
    }

    @Test
    fun `the hinge decides where the parts meet and else the share does`() {
        assertEquals(BookFold(420.dp, 432.dp), paneSplit(852.dp, 0.6f, swapped = false, fold = BookFold(420.dp, 432.dp)))
        assertEquals(480f, paneSplit(800.dp, 0.6f, swapped = false, fold = null).start.value, 0.1f)
        assertEquals(320f, paneSplit(800.dp, 0.6f, swapped = true, fold = null).start.value, 0.1f)
        assertEquals(400f, paneSplit(700.dp, 0.7f, swapped = false, fold = null).end.value, 0.1f)
    }

    @Test
    fun `the live view is for low windows beside another app`() {
        assertTrue(followFits(380.dp, split = true))
        assertFalse(followFits(380.dp, split = false))
        assertFalse(followFits(880.dp, split = true))
    }

    @Test
    fun `a short nod counts and folding does not`() {
        fun run(vararg steps: Pair<Float, Long>) = NudgeDetector().let { d -> steps.map { d.nodded(it.first, it.second) }.any { it } }
        assertTrue(run(180f to 0L, 150f to 200L, 130f to 400L, 160f to 600L, 178f to 800L))
        assertFalse(run(180f to 0L, 150f to 200L, 178f to 4000L))
        assertFalse(run(180f to 0L, 40f to 400L, 178f to 900L))
        assertFalse(run(180f to 0L, 164f to 100L, 178f to 200L))
        // Coming out of the pocket.
        assertFalse(run(120f to 0L, 178f to 200L))
    }

    @Test
    fun `the flash follows opening closing and bending but not turning`() {
        val flat = Shape(foldable = true, inner = true, bent = false)
        assertNull(foldMove(null, flat))
        assertNull(foldMove(flat, flat))
        assertEquals(FoldMove.CLOSE, foldMove(flat, flat.copy(bent = true)))
        assertEquals(FoldMove.OPEN, foldMove(flat.copy(bent = true), flat))
        assertEquals(FoldMove.CLOSE, foldMove(flat, flat.copy(inner = false)))
        assertEquals(FoldMove.OPEN, foldMove(flat.copy(inner = false), flat.copy(bent = true)))
        assertNull(foldMove(flat, Shape(foldable = false, inner = false, bent = false)))
    }

    @Test
    fun `shortcuts need exactly their keys`() {
        assertEquals(Shortcut.NEW_CHAT, shortcutFor(KeyEvent.KEYCODE_N, ctrl = true, shift = false, alt = false))
        assertEquals(Shortcut.SECOND_CHAT, shortcutFor(KeyEvent.KEYCODE_N, ctrl = true, shift = true, alt = false))
        assertNull(shortcutFor(KeyEvent.KEYCODE_N, ctrl = false, shift = false, alt = false))
        assertNull(shortcutFor(KeyEvent.KEYCODE_N, ctrl = true, shift = false, alt = true))
        // These belong to the text.
        for (key in listOf(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_C, KeyEvent.KEYCODE_V, KeyEvent.KEYCODE_X, KeyEvent.KEYCODE_Z)) {
            assertNull(shortcutFor(key, ctrl = true, shift = false, alt = false))
        }
    }

    @Test
    fun `panes open only where they fit and close from the top`() {
        val panes = SidePanes()
        val file = SidePreview.File("a.txt", "a")
        assertFalse(panes.show(file))
        assertNull(panes.preview)
        panes.fits = true
        panes.toggleSecond()
        panes.both = true
        assertTrue(panes.asksBoth)
        assertTrue(panes.show(file))
        assertTrue(panes.close())
        assertNull(panes.preview)
        assertTrue(panes.showsSecond)
        assertTrue(panes.close())
        assertFalse(panes.showsSecond)
        assertFalse(panes.asksBoth)
        assertFalse(panes.close())
        panes.settings = FoldSettings().with(FoldFeature.PANEL, false).with(FoldFeature.SECOND_CHAT, false)
        assertFalse(panes.show(file))
        panes.toggleSecond()
        assertFalse(panes.showsSecond)
    }

    @Test
    fun `the screen of the AI is beside the chat on wide screens and where the user asks for it`() {
        assertEquals(PhonePlace.BESIDE, phonePlace(850.dp, 900.dp, panes = true))
        assertEquals(PhonePlace.BESIDE, phonePlace(890.dp, 400.dp, panes = false))
        assertEquals(PhonePlace.ABOVE, phonePlace(412.dp, 915.dp, panes = false))
        assertNull(phonePlace(412.dp, 400.dp, panes = false))
        val panes = SidePanes()
        panes.phoneRuns = true
        panes.phonePlace = PhonePlace.ABOVE
        assertFalse(panes.showsPhone)
        panes.wishPhone(true)
        assertTrue(panes.showsPhone)
        panes.phoneWish = null
        panes.fits = true
        panes.phonePlace = PhonePlace.BESIDE
        assertTrue(panes.showsPhone)
        panes.show(SidePreview.File("a.txt", "a"))
        assertFalse(panes.showsPhone)
        assertTrue(panes.close())
        assertTrue(panes.showsPhone)
        assertTrue(panes.close())
        assertFalse(panes.showsPhone)
        assertTrue(panes.offersPhone)
        panes.wishPhone(true)
        panes.toggleSecond()
        assertTrue(panes.showsSecond)
        assertFalse(panes.showsPhone)
        panes.settings = FoldSettings().with(FoldFeature.PHONE_SCREEN, false)
        panes.phoneWish = null
        assertFalse(panes.showsPhone)
        panes.wishPhone(true)
        assertTrue(panes.showsPhone)
        panes.phoneRuns = false
        assertFalse(panes.showsPhone)
    }

    @Test
    fun `the front screen has a switch for each kind and can be left`() {
        val panes = SidePanes()
        assertFalse(panes.showsCover)
        panes.cover = CoverKind.SMALL
        assertTrue(panes.showsCover)
        panes.coverLeft = true
        assertFalse(panes.showsCover)
        panes.coverLeft = false
        panes.cover = CoverKind.TALL
        assertFalse(panes.showsCover)
        panes.settings = FoldSettings().with(FoldFeature.COVER_TALL, true).with(FoldFeature.COVER, false)
        assertTrue(panes.showsCover)
        panes.cover = CoverKind.SMALL
        assertFalse(panes.showsCover)
    }

    @Test
    fun `only own files can be dragged out and under a plain name`() {
        assertNull(draggedFrom(SidePreview.Media(listOf("https://example.com/a.png"), 0)))
        assertEquals("image/png", draggedFrom(SidePreview.Media(listOf("/data/a.png"), 0))?.mimeType)
        assertEquals("passwd", draggedFrom(SidePreview.File("../../etc/passwd", "x"))?.name)
        assertEquals("file", draggedFrom(SidePreview.File("..", "x"))?.name)
    }

    @Test
    fun `the face sleeps when muted and moves its mouth only while speaking`() {
        val loud = List(7) { 1f }
        assertTrue(faceLook(VoiceChatUiState(VoiceChatPhase.LISTENING, isMuted = true), 0f).open < 0.1f)
        assertTrue(faceLook(VoiceChatUiState(VoiceChatPhase.LISTENING, spectrumBars = loud), 0f).mouth.all { it == 0f })
        assertTrue(faceLook(VoiceChatUiState(VoiceChatPhase.AI_SPEAKING, spectrumBars = loud), 0f).mouth.all { it == 1f })
    }

    @Test
    fun `the face in a text chat follows the steps of the answer`() {
        fun message(vararg types: String, text: String = "") = com.newoether.agora.model.ChatMessage(
            text = text, participant = com.newoether.agora.model.Participant.MODEL, segments = types.map { com.newoether.agora.model.MessageSegment(it) })
        assertEquals(ChatMood.THINKS, chatMood(message()))
        assertEquals(ChatMood.THINKS, chatMood(message("thought")))
        assertEquals(ChatMood.WORKS, chatMood(message("thought", "tool")))
        assertEquals(ChatMood.WRITES, chatMood(message("tool", "answer")))
        assertEquals(ChatMood.WRITES, chatMood(message(text = "Hi")))
    }

    @Test
    fun `feelings come from words and work, without the help of the AI`() {
        fun step(type: String, state: String? = null) = com.newoether.agora.model.MessageSegment(type, toolState = state)
        assertEquals(Feeling.CELEBRATING, feelingOf(emptyList(), "Oh no 😢 but wait 🎉"))
        assertEquals(Feeling.LOVING, feelingOf(emptyList(), "Thanks ❤️"))
        assertEquals(Feeling.GRATEFUL, feelingOf(emptyList(), "Thanks for the file."))
        assertEquals(Feeling.DISAPPOINTED, feelingOf(emptyList(), "Danke! Leider fehlt eine Seite."))
        assertEquals(Feeling.CALM, feelingOf(emptyList(), "The lollipop is wowed."))
        assertEquals(Feeling.CALM, feelingOf(emptyList(), "Thanks! " + "The next step is easy. ".repeat(100)))
        assertEquals(Feeling.THOUGHTFUL, feelingOf(listOf(step("thought")), null))
        assertEquals(Feeling.FOCUSED, feelingOf(listOf(step("thought"), step("tool")), null))
        assertEquals(Feeling.WORRIED, feelingOf(listOf(step("tool", com.newoether.agora.model.ToolExecutionStates.FAILED)), null))
        assertEquals(Feeling.SAD, feelingOf(emptyList(), "Yay 🎉", "sad"))
        assertEquals(Feeling.CELEBRATING, feelingOf(emptyList(), "Yay 🎉", "smug"))
    }

    @Test
    fun `the AI hears of its face only while it has one`() {
        val all = com.newoether.agora.data.FoldSettings()
        assertEquals(FEELINGS_NOTE, feelingsNote(all))
        assertEquals(null, feelingsNote(all.with(com.newoether.agora.data.FoldFeature.FEELINGS, false)))
        assertEquals(null, feelingsNote(all.with(com.newoether.agora.data.FoldFeature.TEXT_FACE, false).with(com.newoether.agora.data.FoldFeature.FACE, false)))
    }

    @Test
    fun `a face that reads aloud changes where the text does`() {
        val text = "**All** files are here. One is broken."
        assertEquals(listOf(0 to Feeling.HAPPY, 0 to Feeling.HAPPY, 15 to Feeling.WORRIED), spokenFeelings(text, listOf(0 to "happy", 24 to "worried")))
        assertEquals(listOf(0 to Feeling.CALM, 7 to Feeling.CELEBRATING, 12 to Feeling.SAD), spokenFeelings("It works. Great! 🎉 Bye 😢", emptyList()))
    }

    @Test
    fun `a voice does not read emojis aloud`() {
        assertEquals(listOf("Done! See you."), com.newoether.agora.speech.TtsTextPreprocessor.splitIntoChunks("Done! 🎉 See you. 👋🏽❤️"))
    }

    @Test
    fun `an expression moves on from where it is`() {
        val sad = Feeling.SAD.expression
        assertEquals(sad, Expression().toward(sad, 1f))
        assertEquals(-0.5f, Expression().toward(sad, 0.5f).smile, 0.001f)
        assertEquals(1f, blink(0.1f))
        assertTrue(blink(0.325f) < 0.1f)
    }

    @Test
    fun `a glitch comes in bursts and only with a strong feeling`() {
        val times = List(600) { it / 600f }
        assertTrue(times.all { glitchAt(it, Feeling.CALM.expression.glitch) == 0f })
        assertTrue(times.count { glitchAt(it, Feeling.ANGRY.expression.glitch) > 0f } in 60..150)
    }

    @Test
    fun `the friend starts and ends every act in its usual place`() {
        for (act in FriendAct.entries) {
            for (time in listOf(0f, 0.28f, 0.86f, 0.99f)) assertEquals("$act $time", FriendPose(), act.pose(time))
            val poses = List(601) { act.pose(it / 600f) }
            assertTrue("$act does something", poses.any { it != FriendPose() })
            // A hundredth of a second later he is still almost where he was.
            poses.zipWithNext { a, b -> assertTrue("$act jumps", kotlin.math.abs(a.up - b.up) < 4f && kotlin.math.abs(a.turn - b.turn) < 3f && kotlin.math.abs(a.nod - b.nod) < 3f) }
        }
        assertEquals(FriendAct.entries.toSet(), (0..7).map { FriendAct.of(it) }.toSet())
    }

    @Test
    fun `every feature has one switch and its own words`() {
        val shown = foldGroups.flatMap { it.second } + faceFeatures + looksFeatures
        assertEquals(FoldFeature.entries.toSet(), shown.toSet())
        assertEquals(FoldFeature.entries.size, shown.size)
        assertEquals(FoldFeature.entries.size, FoldFeature.entries.map { it.key }.toSet().size)
        assertEquals(FoldFeature.entries.size * 2, FoldFeature.entries.flatMap { listOf(it.text.first, it.text.second) }.toSet().size)
        // One level is enough to understand why a switch is grey.
        assertTrue(FoldFeature.entries.mapNotNull { it.needs() }.all { it.needs() == null })
    }
}
