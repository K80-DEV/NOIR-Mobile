package com.newoether.agora.ears

import com.newoether.agora.data.SpeechEngineType
import com.newoether.agora.data.SpeechRecognitionConfig
import com.newoether.agora.tool.McpToolProvider
import com.newoether.agora.tool.ShellToolProvider
import com.newoether.agora.tool.ToolProvider
import com.newoether.agora.tool.WebSearchToolProvider
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EarsTest {
    private val list = listOf("ANN AE1 N", "KIP K IH1 P", "MARA M AA1 R AH0", "MARABLE M EH1 R AH0 B AH0 L")

    @Test
    fun `the sounds of a name come from the list`() {
        assertEquals(listOf("M AA1 R AH0", "M EH1 R AH0"), Sounds.of("Mara", list.asSequence()))
        assertEquals(listOf("K IH1 P"), Sounds.of(" kip! ", list.asSequence()))
        assertEquals(listOf("K IH1 P AE1 N"), Sounds.of("Kip Ann", list.asSequence()))
        assertEquals(emptyList<String>(), Sounds.of("Siobhan", list.asSequence()))
        assertEquals("one unknown word is enough", emptyList<String>(), Sounds.of("Mara Siobhan", list.asSequence()))
        assertEquals(emptyList<String>(), Sounds.of("明", list.asSequence()))
    }

    @Test
    fun `the wish is what comes after the name`() {
        val mara = listOf("Mara")
        assertEquals("what's the weather?", EarsWords.afterName("Mara, what's the weather?", mara))
        assertEquals("turn it off", EarsWords.afterName("Hey Mara, turn it off", mara))
        assertEquals("turn it off", EarsWords.afterName("Okay, Mira. turn it off", mara))
        assertEquals("", EarsWords.afterName("Mara?", mara))
        assertEquals("ça va?", EarsWords.afterName("Zoé, ça va?", listOf("Zoe")))
        assertEquals("time?", EarsWords.afterName("Shavon, time?", listOf("Siobhan", "Shavon")))
        assertEquals("time?", EarsWords.afterName("Mary Ann, time?", listOf("Mary Ann")))
    }

    @Test
    fun `other words are not the name`() {
        val mara = listOf("Mara")
        for (said in listOf("Marmalade is nice", "Marathon runners drink water", "I told Mara about it", "My mother is here", "", "...")) assertNull(said, EarsWords.afterName(said, mara))
    }

    @Test
    fun `orders are only orders if nothing else is said`() {
        val said = mapOf(
            "Lock it up" to Order.LOCK, "lock it up, please." to Order.LOCK, "Lock up!" to Order.LOCK,
            "need your ears" to Order.EARS, "I need you on standby" to Order.STANDBY, "need you on stand-by" to Order.STANDBY,
            "I need your eyes" to Order.EYES, "Need your eyes and ears." to Order.BOTH, "I need your ears and eyes, please" to Order.BOTH,
            "Record." to Order.RECORD, "start recording" to Order.RECORD, "Save it" to Order.SAVE, "Stop recording!" to Order.SAVE,
            "delete it" to Order.DELETE, "Bring it back" to Order.BACK,
            "stop listening" to Order.LOCK, "keep listening" to Order.STANDBY, "take notes, please" to Order.EARS, "I need your years" to Order.EARS, "I need your eyes and years" to Order.BOTH,
        )
        for ((words, order) in said) assertEquals(words, order, Order.of(words))
        for (words in listOf("Lock it up in the safe", "Did you lock it up?", "lock the phone", "", "delete it from my calendar", "record the score in my notes", "what do your eyes see", "do not record", "never delete it", "do not stop listening", "take notes on the meeting tomorrow", "how many years")) {
            assertNull(words, Order.of(words))
        }
    }

    @Test
    fun `a recording is heard along in whole steps`() {
        EarsBeside().use { sound ->
            val part = ShortArray(1_000) { 16_384 }
            repeat(3) { MeetingsNow.tap!!(part, 1_000) }
            assertEquals(STEP, sound.next()!!.size)
            repeat(600) { MeetingsNow.tap!!(part, 1_000) }
            assertEquals("the oldest are dropped, and nothing waits", 0.5f, sound.next()!![0])
        }
        assertNull(MeetingsNow.tap)
    }

    @Test
    fun `gravity says how the phone is held`() {
        assertEquals(android.view.Surface.ROTATION_0, EarsCamera.rotation(0f, 9.8f))
        assertEquals(android.view.Surface.ROTATION_90, EarsCamera.rotation(9.8f, 0f))
        assertEquals(android.view.Surface.ROTATION_270, EarsCamera.rotation(-9.8f, 1f))
        assertEquals(android.view.Surface.ROTATION_180, EarsCamera.rotation(0f, -9.8f))
        assertEquals("flat on a table", android.view.Surface.ROTATION_0, EarsCamera.rotation(0.3f, -0.4f))
    }

    @Test
    fun `it is known which service hears the sentence`() {
        fun config(type: SpeechEngineType, url: String = "") = SpeechRecognitionConfig(name = "My service", type = type, baseUrl = url)
        assertEquals("api.example.com", Ears.online(config(SpeechEngineType.CLOUD, "https://api.example.com/v1")))
        assertEquals("My service", Ears.online(config(SpeechEngineType.CLOUD, "not an address")))
        assertEquals("Android", Ears.online(config(SpeechEngineType.SYSTEM)))
        assertNull(Ears.online(config(SpeechEngineType.LOCAL)))
        assertNull(Ears.online(null))
    }

    @Test
    fun `whatever is not known needs an unlocked phone`() {
        assertEquals(ToolNeed.UNLOCKED, EarsGate.need(mockk<ShellToolProvider>()))
        assertEquals(ToolNeed.UNLOCKED, EarsGate.need(mockk<ToolProvider>()))
        assertEquals(ToolNeed.TRUST, EarsGate.need(mockk<McpToolProvider>()))
        assertEquals(ToolNeed.NOTHING, EarsGate.need(mockk<WebSearchToolProvider>()))
    }

    /** Hears the name once the marked sound was in it. */
    private class Marked(private val atEnd: Boolean = false) : Spotter {
        var begun = 0
        var fed = 0
        private var found = false
        override fun begin() { begun++; found = false }
        override fun hear(samples: FloatArray): Boolean { fed += samples.size; found = found || samples.any { it == MARK }; return found && !atEnd }
        override fun end() = found
    }

    private class Loud : VoiceSense {
        var asked = 0
        override fun speaking(samples: FloatArray): Boolean { asked++; return samples.any { it > 0.05f } }
        override fun forget() = Unit
    }

    private fun quiet() = FloatArray(STEP) { 0.0005f }
    private fun voice(name: Boolean = false) = FloatArray(STEP) { 0.2f }.also { if (name) it[5] = MARK }
    private fun EarsListening.all(vararg frames: FloatArray): FloatArray? { var last: FloatArray? = null; for (frame in frames) add(frame)?.let { last = it }; return last }
    private fun many(count: Int, frame: () -> FloatArray) = Array(count) { frame() }

    @Test
    fun `it takes the whole sentence with the name`() {
        val ears = EarsListening(Loud(), Marked())
        val said = ears.all(*many(10, ::quiet), voice(), voice(true), *many(20, ::voice), *many(6, ::quiet))
        assertNotNull(said)
        assertTrue(said!!.any { it == MARK })
        assertTrue("half a second before it is there", said.size >= EarsListening.BEFORE + 22 * STEP)
        assertNull("and then it waits again", ears.all(*many(20, ::quiet)))
    }

    @Test
    fun `a pause gives the sentence early, and it counts if nothing follows`() {
        val ears = EarsListening(Loud(), Marked())
        ears.all(*many(4, ::quiet), voice(true), *many(4, ::voice))
        assertTrue(ears.taking)
        assertNull("still talking", ears.soFar())
        ears.all(*many(3, ::quiet))
        val early = ears.soFar()
        assertNotNull(early)
        assertNull("once in a pause", ears.soFar())
        assertNull(ears.all(voice()))
        assertFalse("more was said", ears.settled)
        assertNull(ears.all(*many(3, ::quiet)))
        val whole = ears.soFar()!!
        assertTrue(whole.size > early!!.size)
        assertNotNull(ears.all(*many(2, ::quiet)))
        assertTrue(ears.settled)
        ears.all(*many(4, ::quiet), voice(true))
        assertFalse("a new sentence", ears.settled)
    }

    @Test
    fun `the name in the middle of a sentence does not count`() {
        val spotter = Marked()
        val ears = EarsListening(Loud(), spotter)
        assertNull(ears.all(*many(4, ::quiet), *many(20, ::voice), voice(true), *many(10, ::voice), *many(8, ::quiet)))
        assertEquals(1, spotter.begun)
        assertTrue("the model rests after the start", spotter.fed <= EarsListening.START + 2 * STEP)
        assertNotNull("after a pause it counts", ears.all(voice(true), *many(6, ::quiet)))
    }

    @Test
    fun `a bigger model answers only at the end of the start`() {
        val ears = EarsListening(Loud(), Marked(atEnd = true))
        assertNotNull("short", ears.all(*many(4, ::quiet), voice(true), voice(), *many(12, ::quiet)))
        assertNotNull("long", ears.all(*many(4, ::quiet), voice(true), *many(40, ::voice), *many(8, ::quiet)))
    }

    @Test
    fun `nothing runs in a quiet room`() {
        val voice = Loud()
        val spotter = Marked()
        val ears = EarsListening(voice, spotter)
        ears.all(*many(600, ::quiet))
        assertEquals(0, spotter.begun)
        assertEquals(0L, ears.checked)
        assertTrue("asked ${voice.asked}", voice.asked < 30)
    }

    @Test
    fun `steady noise of a road lets the first model rest too, and a voice wakes it`() {
        val random = java.util.Random(3)
        val road = { FloatArray(STEP) { (random.nextGaussian() * 0.01).toFloat() } }
        val voice = Loud()
        val ears = EarsListening(voice, Marked())
        ears.all(*many(200, road))
        val before = voice.asked
        ears.all(*many(200, road))
        assertEquals(before, voice.asked)
        assertNotNull(ears.all(voice(true), voice(), *many(8, road)))
    }

    @Test
    fun `a sentence without an end is cut off`() {
        val ears = EarsListening(Loud(), Marked())
        assertNotNull(ears.all(quiet(), voice(true), *many(EarsListening.LONGEST / STEP + 2, ::voice)))
    }

    @Test
    fun `a lesson keeps only what helps`() {
        val lesson = Ears.lesson("Siobhan", listOf("SH IH0 V AO1 N", "SH IH0 V AO1 N", "SH IH1", ""), listOf("Shavon.", "Shavon", "a", "I have no idea what you want from me"))
        assertEquals(Taught("Siobhan", listOf("SH IH0 V AO1 N"), listOf("Shavon")), lesson)
        assertEquals("a short name has few sounds", listOf("J OW1"), Ears.lesson("Jo", listOf("J OW1", "J"), emptyList()).pieces)
    }

    @Test
    fun `the battery is only measured away from the charger`() {
        var now = 0L
        var reading = EarsBattery.Reading(80, 4_000_000, false)
        fun after(minutes: Int, last: EarsBattery.Reading): EarsUse? {
            now = 0
            reading = EarsBattery.Reading(80, 4_000_000, false)
            val battery = EarsBattery({ now }, { reading })
            now = minutes * 60_000L
            reading = last
            return battery.result(7)
        }
        assertEquals(EarsUse(60, 2f, 7), after(60, EarsBattery.Reading(78, 3_900_000, false)))
        assertEquals("without a counter", EarsUse(60, 3f, 7), after(60, EarsBattery.Reading(77, null, false)))
        assertNull(after(5, EarsBattery.Reading(80, 3_990_000, false)))
        assertNull(after(60, EarsBattery.Reading(82, 4_100_000, true)))
    }

    @Test
    fun `the noise of a car keeps the voice`() {
        val said = FloatArray(16_000) { kotlin.math.sin(it / 9f) * 0.1f }
        val noisy = NameSpotter.inCar(said, 0.25f)
        val noise = kotlin.math.sqrt(said.indices.sumOf { val d = (noisy[it] - said[it]).toDouble(); d * d } / said.size)
        assertEquals(0.0707 * 0.25, noise, 0.002)
    }

    private companion object {
        const val STEP = EarsMicrophone.STEP
        const val MARK = 0.777f
    }
}
