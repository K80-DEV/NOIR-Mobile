package com.newoether.agora.meeting

import android.app.Application
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.rules.TemporaryFolder
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Whole recordings, with a pretend voice for each person: the loudness of a sample says who speaks, and 0 is a pause. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MeetingWritingTest {
    @get:Rule val folder = TemporaryFolder()
    private val files by lazy { MeetingFiles(File(folder.root, "meetings")) }

    /** [who] speaks each second. */
    private fun record(vararg who: Int, id: String = "0".repeat(32)): String {
        if (files.find(id) == null) files.save(Meeting(id, "Test", 1))
        WavWriter(files.wav(id)).use { out ->
            for (one in who) out.write(ShortArray(16_000) { i -> if (i < 1_600) 0 else (one * 1_000).toShort() }, 16_000)
        }
        files.change(id) { it.copy(durationMs = WavAudio(files.wav(id)).use { sound -> sound.durationMs }) }
        return id
    }

    private fun voice(sample: Float) = Math.round(sample * 32.768f)
    /** The recording around a voice also catches a little of the next one. */
    private fun most(samples: FloatArray) = samples.map(::voice).filter { it != 0 }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: 0
    private fun vector(voice: Int) = FloatArray(12) { if (it == voice) 1f else 0.05f }

    private inner class Tools : VoiceTools {
        var separated = 0
        override fun separate(samples: FloatArray): List<List<Span>> {
            separated++
            val out = sortedMapOf<Int, MutableList<Span>>()
            var from = 0
            while (from < samples.size) {
                val now = voice(samples[from])
                var to = from
                while (to < samples.size && voice(samples[to]) == now) to++
                if (now != 0) out.getOrPut(now) { mutableListOf() } += Span(from / 16L, to / 16L)
                from = to
            }
            return out.values.toList()
        }
        override fun print(samples: FloatArray) = most(samples).takeIf { it != 0 }?.let(::vector)
        override fun close() = Unit
    }

    /** Hears "one", "two" and so on, depending on whose voice it is. */
    private open inner class TestEar(override val hearing: CloudHearing = CloudHearing(Hearing.TEXT, 30_000), override val id: String = "test", override val parallel: Int = 1) : Ear {
        override val name = "Test model"
        var texts = 0
        var sounds = 0
        val words = listOf("", "one", "two", "three", "four", "five", "Hi, I'm Dana.")
        override suspend fun text(samples: FloatArray): String { texts++; return words[most(samples)] }
        override suspend fun timed(sound: File, expected: Int?): List<Heard>? {
            sounds++
            val all = WavAudio(sound).use { it.floats(0, it.samples.toInt()) }
            return (0 until (all.size + 15_999) / 16_000).mapNotNull { second ->
                val now = voice(all.getOrElse(second * 16_000 + 8_000) { 0f })
                if (now == 0) null else Heard(second * 1000L + 100, second * 1000L + 1000, words[now], if (hearing.hearing == Hearing.SPEAKERS) "speaker_${(now + sounds) % 7}" else null)
            }
        }
    }

    private val copy: (WavAudio, File, Long, Long, () -> Unit) -> Unit = { audio, file, from, to, _ ->
        file.delete()
        WavWriter(file).use { out -> audio.shorts(from * PER_MS, ((to - from) * PER_MS).toInt()).let { out.write(it, it.size) } }
    }

    private fun writer(tools: VoiceTools? = Tools(), report: (Working) -> Unit = {}) = MeetingWriter(files, copy, { tools }, report)
    private fun live(id: String, ear: Ear, tools: VoiceTools? = Tools(), by: VoicesBy = VoicesBy.AUTO, known: List<KnownVoice> = emptyList(), fix: (String) -> String = { it }) = LiveWriter(files, id, ear, by, tools, null, { known }, fix, copy)
    private fun said(id: String) = files.find(id)!!.turns.map { it.person to it.text }

    @Test fun writesDownWhoSaidWhat() = runBlocking {
        val id = record(1, 1, 2, 1, 0, 3)
        writer().write(id, TestEar(), VoicesBy.AUTO, emptyList())
        val meeting = files.find(id)!!
        assertEquals(MeetingState.DONE, meeting.state)
        assertEquals("Test model", meeting.writtenBy)
        assertEquals("the most talkative first", listOf(1, 2, 1, 3), meeting.turns.map { it.person }.map { if (it == 1) 1 else if (it == meeting.turns[1].person) 2 else 3 })
        assertEquals(listOf("one", "two", "one", "three"), meeting.turns.map { it.text })
        assertEquals(3, meeting.people.size)
        assertEquals(setOf(1, 2, 3), files.prints(id).keys)
        assertFalse(files.progress(id).heard.isNotEmpty())
    }

    @Test fun silenceIsSkippedIfNobodySpeaks() = runBlocking {
        val id = record(1, 2, 2)
        var asked = 0
        LiveWriter(files, id, TestEar(), VoicesBy.AUTO, Tools(), null, { emptyList() }, { it }, copy, voice = object : com.newoether.agora.ears.VoiceSense {
            override fun speaking(samples: FloatArray): Boolean { asked++; return false }
            override fun forget() = Unit
        }).use { live ->
            while (live.step(last = true)) Unit
            assertTrue("it still gets to the end", asked > 0 && live.done == WavAudio(files.wav(id)).use { it.durationMs })
        }
        assertEquals(emptyList<Turn>(), files.find(id)!!.turns)
        assertNull("nothing was even prepared", files.find(id)!!.writtenBy)
    }

    @Test fun peopleAreKnownAgainAndNamedByThemselves() = runBlocking {
        val id = record(2, 2, 6, 6, 3)
        writer().write(id, TestEar(), VoicesBy.AUTO, listOf(KnownVoice("k", "Kim", vector(2)), KnownVoice("x", "Nobody", vector(9))))
        val meeting = files.find(id)!!
        val names = meeting.turns.associate { it.text to meeting.people.first { one -> one.id == it.person } }
        assertEquals("Kim" to "k", names["two"]!!.let { it.name to it.voice })
        assertEquals("Dana" to true, names["Hi, I'm Dana."]!!.let { it.name to it.heard })
        assertEquals("", names["three"]!!.name)
    }

    @Test fun namesStayWhenEverythingIsWrittenAgain() = runBlocking {
        val id = record(1, 2, 2)
        writer().write(id, TestEar(), VoicesBy.AUTO, emptyList())
        val first = files.find(id)!!.turns.first { it.text == "one" }.person!!
        files.change(id) { it.renamed(first, "Ann") }
        writer().write(id, TestEar(id = "other"), VoicesBy.AUTO, emptyList())
        val again = files.find(id)!!
        assertEquals("Ann", again.people.first { one -> one.id == again.turns.first { it.text == "one" }.person }.name)
        assertEquals(1, again.people.count { it.name == "Ann" })
        assertNull(again.people.first { it.name == "Ann" }.voice)
    }

    @Test fun aServiceThatTellsVoicesApart() = runBlocking {
        // Three parts, with other labels in each.
        val id = record(*IntArray(30) { if (it % 6 < 3) 1 else 2 })
        val ear = TestEar(CloudHearing(Hearing.SPEAKERS, 16_000))
        val tools = Tools()
        writer(tools).write(id, ear, VoicesBy.AUTO, emptyList())
        assertEquals("the service did it", 0, tools.separated)
        assertEquals(3, ear.sounds)
        assertEquals(2, files.find(id)!!.people.size)
        assertEquals(1, files.find(id)!!.turns.filter { "one" in it.text!! }.map { it.person }.distinct().size)
        writer(tools).write(id, TestEar(CloudHearing(Hearing.SPEAKERS, 16_000)), VoicesBy.PHONE, emptyList())
        assertEquals("now the phone does", 1, tools.separated)
        assertEquals(2, files.find(id)!!.people.size)
        writer(tools).write(id, TestEar(), VoicesBy.NOBODY, emptyList())
        assertTrue(files.find(id)!!.people.isEmpty() && files.find(id)!!.turns.all { it.person == null } && files.find(id)!!.turns.isNotEmpty())
    }

    @Test fun anOwnServerWithoutTimesStillWorks() = runBlocking {
        val id = record(1, 2)
        val ear = object : TestEar(CloudHearing(Hearing.TIMES, 600_000)) { override suspend fun timed(sound: File, expected: Int?): List<Heard>? = null }
        writer().write(id, ear, VoicesBy.AUTO, emptyList())
        assertEquals(listOf("one", "two"), files.find(id)!!.turns.map { it.text })
    }

    @Test fun goesOnWhereItStopped() = runBlocking {
        val id = record(1, 2, 3, 4, 5)
        val ear = object : TestEar() { override suspend fun text(samples: FloatArray): String { if (texts == 3) throw IOException("No network"); return super.text(samples) } }
        val tools = Tools()
        var time = 0L
        fun one() = MeetingWriter(files, copy, { tools }, {}, clock = { time += 10_000; time })
        try { one().write(id, ear, VoicesBy.AUTO, emptyList()); fail() } catch (e: IOException) { assertEquals("No network", e.message) }
        val next = TestEar()
        one().write(id, next, VoicesBy.AUTO, emptyList())
        assertEquals("only what was missing", 2, next.texts)
        assertEquals(1, tools.separated)
        assertEquals(listOf("one", "two", "three", "four", "five"), files.find(id)!!.turns.map { it.text })
        // Another model starts anew.
        files.progress(id, null)
    }

    @Test fun deletedInTheMeantime() = runBlocking {
        val id = record(1, 2)
        val ear = object : TestEar() { override suspend fun text(samples: FloatArray): String { files.delete(id); return super.text(samples) } }
        runCatching { writer().write(id, ear, VoicesBy.AUTO, emptyList()) }
        assertNull(files.find(id))
        assertFalse(files.folder(id).exists())
    }

    @Test fun writesAlongAndKnowsPeopleAgain() = runBlocking {
        val id = record(*IntArray(24) { if (it < 12) 1 else 2 })
        val ear = TestEar()
        live(id, ear).use { live ->
            assertFalse("not enough yet", live.step(false))
            record(*IntArray(30) { if (it < 12) 3 else 1 }, id = id)
            assertTrue(live.step(false))
            assertTrue(live.done in 20_000..25_000)
            assertEquals(listOf(1 to "one", 2 to "two"), said(id))
            assertTrue(live.step(false))
            assertFalse(live.step(false))
            assertTrue(live.step(true))
            assertFalse("the end", live.step(true))
        }
        val meeting = files.find(id)!!
        assertEquals(3, meeting.people.size)
        assertEquals(1, meeting.turns.filter { "one" in it.text!! }.map { it.person }.distinct().size)
        assertEquals(1, meeting.turns.filter { "three" in it.text!! }.map { it.person }.distinct().size)
        assertTrue(meeting.turns.zipWithNext().all { (a, b) -> a.end <= b.start && a.start < b.start })
        assertEquals(54_000L, files.progress(id).live)
    }

    @Test fun anotherWriterGoesOnAfterTheRecording() = runBlocking {
        val id = record(*IntArray(30) { 1 })
        live(id, TestEar()).use { assertTrue(it.step(false)) }
        files.change(id) { it.renamed(1, "Ann") }
        val ear = TestEar()
        live(id, ear).use { while (it.step(true)) Unit }
        assertEquals("nothing twice", 1, ear.texts)
        assertEquals(listOf("Ann"), files.find(id)!!.people.map { it.name })
    }

    @Test fun correctionsCountFromThenOn() = runBlocking {
        // Voice 2 sounds a lot like voice 1 in this room.
        val alike = object : VoiceTools by Tools() {
            val real = Tools()
            override fun print(samples: FloatArray) = when (most(samples)) { 2 -> floatArrayOf(1f, 0.9f); 1 -> floatArrayOf(1f, 0f); 3 -> floatArrayOf(1f, 0.85f); else -> null }
        }
        fun spoken(vararg parts: Pair<Int, Int>) = parts.flatMap { (who, seconds) -> List(seconds) { who } + List(3) { 0 } }.toIntArray()
        val id = record(*spoken(1 to 15, 2 to 15))
        live(id, TestEar(), alike).use { live ->
            while (live.step(true)) Unit
            assertEquals("mixed up", 1, files.find(id)!!.people.size)
            val wrong = files.find(id)!!.turns.first { "two" in it.text!! }
            files.change(id) { meeting ->
                val changed = meeting.reassigned(meeting.turns.indexOf(wrong), null)
                changed.copy(corrections = listOf(Correction(false, 1, 2, wrong.start, wrong.end)))
            }
            record(*spoken(3 to 10, 1 to 10), id = id)
            while (live.step(true)) Unit
        }
        val meeting = files.find(id)!!
        assertNotNull(meeting.corrections.single().alike)
        assertEquals("from the correction on, 3 is nearer to 2 than to 1", 2, meeting.turns.first { "three" in it.text!! }.person)
        assertEquals(1, meeting.turns.last { "one" in it.text!! }.person)
    }

    @Test fun liveWithTimesAndWithoutVoices() = runBlocking {
        val id = record(*IntArray(26) { if (it % 2 == 0) 1 else 2 })
        live(id, TestEar(CloudHearing(Hearing.TIMES, 600_000)), fix = { it.replace("one", "ONE") }).use { while (it.step(true)) Unit }
        assertEquals(26, files.find(id)!!.turns.sumOf { it.text!!.split(' ').size })
        assertTrue(files.find(id)!!.turns.any { "ONE" in it.text!! } && files.find(id)!!.turns.none { "one" in it.text!! })
        val other = record(*IntArray(26) { 1 }, id = "1".repeat(32))
        live(other, TestEar(), tools = null).use { while (it.step(true)) Unit }
        assertTrue(files.find(other)!!.people.isEmpty() && files.find(other)!!.turns.isNotEmpty())
        assertFalse(File(files.folder(id), "live.wav").exists() || File(files.folder(id), "live.m4a").exists())
    }

    @Test fun howAlikeVoicesHaveToBe() {
        fun same(alike: Float) = Correction(true, 1, 2, alike = alike)
        fun different(alike: Float) = Correction(false, 1, 2, alike = alike)
        fun check(expected: Float, vararg all: Correction) = assertTrue("$expected ${sameFrom(0.6f, all.toList())}", abs(expected - sameFrom(0.6f, all.toList())) < 0.001f)
        check(0.6f)
        check(0.6f, Correction(false, 1, 2))
        check(0.6f, same(0.8f), different(0.3f))
        check(0.48f, same(0.5f))
        check(0.72f, different(0.7f))
        check(0.6f, same(0.5f), different(0.7f))
        check(0.35f, same(0.1f))
        check(0.88f, different(0.99f))
    }

    @Test fun groupsVoices() {
        fun piece(voice: Int, ms: Long, at: Long = 0) = VoicePiece(listOf(Span(at, at + ms)), vector(voice))
        val all = listOf(piece(1, 5_000), piece(2, 9_000), piece(1, 6_000), piece(3, 4_000), piece(3, 500))
        val groups = groupVoices(all)
        assertEquals(listOf(11_000L, 9_000L, 4_500L), groups.map { group -> group.sumOf { it.length } })
        assertEquals(2, groupVoices(all, expected = 2).size)
        assertEquals(1, groupVoices(all, sameFrom = 0f).size)
        assertEquals(0, groupVoices(emptyList()).size)
        assertEquals("without a sound to compare", 2, groupVoices(listOf(VoicePiece(listOf(Span(0, 1))), VoicePiece(listOf(Span(1, 2))))).size)
        assertEquals(listOf("a", null, "c"), recognize(listOf(vector(1), vector(5), vector(3)), listOf(KnownVoice("c", "C", vector(3)), KnownVoice("a", "A", vector(1)))).map { it?.id })
        assertEquals("only once", listOf("a", null), recognize(listOf(vector(1), vector(1)), listOf(KnownVoice("a", "A", vector(1)))).map { it?.id })
    }

    @Test fun theBookOfVoices() {
        val file = File(folder.root, "voices")
        fun book() = VoiceBook(file, seal = { it.reversed() }, open = { it.reversed() })
        val first = book().remember(" Ann\n", vector(1), 5_000)
        assertFalse("not readable", "Ann" in file.readText())
        val again = book()
        assertEquals(first.id, again.remember("ann", vector(1), 5_000).id)
        assertEquals(10_000L, again.voices.value.single().heardMs)
        again.rename(first.id, "Bea"); assertEquals("Bea", book().voices.value.single().name)
        again.forget(first.id); assertTrue(book().voices.value.isEmpty())
        try { VoiceBook(File(folder.root, "x"), seal = { null }, open = { it }).remember("A", vector(1), 1); fail() } catch (e: IOException) { assertFalse(File(folder.root, "x").exists()) }
    }

    @Test fun filesSurviveARestart() {
        val id = record(1, 1)
        files.change(id) { it.copy(state = MeetingState.RECORDING, durationMs = 0) }
        val broken = File(folder.root, "meetings/" + "2".repeat(32)).apply { mkdirs() }
        File(broken, "meeting.json").writeText("{")
        val after = MeetingFiles(File(folder.root, "meetings"))
        assertEquals(MeetingState.WAITING to 2_000L, after.meetings.value.single().let { it.state to it.durationMs })
        assertTrue("never thrown away", broken.exists())
        try { after.folder("../x"); fail() } catch (_: IllegalArgumentException) { }
    }
}
