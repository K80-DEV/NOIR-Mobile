package com.newoether.agora.meeting

import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable

/** Who finds out which voice is whose. */
@Serializable
internal enum class VoicesBy { AUTO, PHONE, NOBODY }

/** What turns speech into text: a model on this phone, a service, or a server of one's own. */
internal interface Ear {
    /** Changes whenever the same recording could come out differently, so that half a transcript is never continued with something else. */
    val id: String
    val name: String
    val hearing: CloudHearing
    /** How many pieces it can work on at the same time. */
    val parallel: Int get() = 1

    /** Gets a chance to find the fastest processor before the work begins. */
    suspend fun prepare(sample: FloatArray) = Unit
    suspend fun text(samples: FloatArray): String

    /** Null if it cannot say when something was said, although that was expected. */
    suspend fun timed(sound: File, expected: Int?): List<Heard>?
}

internal enum class Stage { PREPARING, CLEANING, VOICES, TEXT, FINISHING }

internal data class Working(val stage: Stage, val done: Float = 0f)

/**
 * Writes down a recording: finds the voices, gets the text, and puts both together. Everything is done in parts, so
 * that hours of sound need no more memory than minutes, and what is done is kept if it has to stop.
 */
internal class MeetingWriter(
    private val files: MeetingFiles,
    private val encode: (WavAudio, File, Long, Long, () -> Unit) -> Unit,
    /** Null if the models for that are not on this phone. */
    private val voiceTools: () -> VoiceTools?,
    private val report: (Working) -> Unit,
    /** Only asked if the sound is to be cleaned. */
    private val noiseTool: () -> NoiseTool = { error("No noise filter") },
    private val fix: (String) -> String = { it },
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private var saved = Long.MIN_VALUE

    suspend fun write(id: String, ear: Ear, by: VoicesBy, known: List<KnownVoice>, clean: Boolean = false) {
        val meeting = files.find(id) ?: return
        report(Working(Stage.PREPARING))
        WavAudio(files.wav(id)).use { audio ->
            if (clean) cleaned(id, audio)
            val clear = if (clean) WavAudio(files.cleaned(id)) else null
            val tools = try {
                if (by == VoicesBy.NOBODY) null else voiceTools()
            } catch (e: Exception) {
                clear?.close()
                throw e
            }
            try {
                Run(meeting, audio, clear ?: audio, ear, by, known, tools, clean).all()
            } finally {
                tools?.close()
                clear?.close()
            }
        }
        files.cleaned(id).delete()
        files.progress(id, null)
    }

    private suspend fun cleaned(id: String, audio: WavAudio) {
        if (files.cleaned(id).isFile) return
        val context = currentCoroutineContext()
        noiseTool().use { tool -> cleanAll(audio, files.cleaned(id), tool) { done -> context.ensureActive(); report(Working(Stage.CLEANING, done)) } }
    }

    private inner class Run(
        private val meeting: Meeting, private val audio: WavAudio,
        /** For the text. Measured: a filter removes most of the noise, but voices are harder to tell apart afterwards, so those come from [audio]. */
        private val clear: WavAudio,
        private val ear: Ear, private val by: VoicesBy, private val known: List<KnownVoice>, private val tools: VoiceTools?, private val clean: Boolean,
    ) {
        private val id = meeting.id
        private var progress = files.progress(id)
        private lateinit var alive: () -> Unit

        suspend fun all() {
            val context = currentCoroutineContext()
            alive = { context.ensureActive() }
            loudest()?.let { ear.prepare(it); (tools as? VoiceSeparator)?.measureOnce(it) }
            val timed = if (ear.hearing.hearing == Hearing.TEXT) null else timed()
            val separates = by == VoicesBy.AUTO && timed != null && timed.any { part -> part.any { it.speaker != null } }
            val corrections = if (tools == null || meeting.corrections.isEmpty()) meeting.corrections else measured(meeting.corrections, files.prints(id)) { start, end -> tools.print(audio.between(start, end)) }
            // From here on the numbers of the people mean something else, but how alike they were still counts.
            files.change(id) { it.copy(corrections = corrections.filter { one -> one.alike != null }) }
            val from = sameFrom(SAME_VOICE, corrections)
            val groups = when {
                by == VoicesBy.NOBODY -> emptyList()
                separates -> groupVoices(timed!!.flatMap(::labelled), meeting.expected, from)
                tools != null -> groupVoices(voices(), meeting.expected, from)
                else -> emptyList()
            }
            val voices = turnsOf(groups, if (timed == null) TURN_MS else Long.MAX_VALUE)
            val turns = if (timed != null) assign(timed.flatten(), voices) else texts(voices.ifEmpty { quietCuts(audio, TURN_MS, TURN_MS / 3).map { Turn(it.first, it.last) } })
            report(Working(Stage.FINISHING))
            finish(joinTurns(turns.filter { !it.text.isNullOrBlank() }).map { it.copy(text = fix(it.text!!)) }, groups)
        }

        /** Where the most is said, to try out processors with something real. */
        private fun loudest(): FloatArray? {
            val length = SAMPLE_MS
            if (audio.durationMs < length) return audio.between(0, audio.durationMs).takeIf { it.isNotEmpty() }
            val starts = (0 until 12).map { (audio.durationMs - length) * it / 12 }
            return starts.map { audio.between(it, it + length) }.maxBy { part -> part.sumOf { (it * it).toDouble() } }
        }

        private suspend fun voices(): List<VoicePiece> {
            val parts = quietCuts(audio, PART_MS, 20_000)
            if (progress.voices.size > parts.size) progress = progress.copy(voices = emptyList())
            for (index in progress.voices.size until parts.size) {
                report(Working(Stage.VOICES, index.toFloat() / parts.size))
                alive()
                val part = parts[index]
                val found = tools!!.separate(audio.between(part.first, part.last)).map { spans -> piece(spans.map { Span(it.start + part.first, it.end + part.first) }) }
                keep(progress.copy(voices = progress.voices + listOf(found)))
            }
            return progress.voices.flatten()
        }

        /** The longest pieces of a voice are the clearest. */
        private fun piece(spans: List<Span>): VoicePiece {
            if (tools == null) return VoicePiece(spans)
            val chosen = mutableListOf<FloatArray>()
            var length = 0L
            for (span in spans.sortedByDescending { it.length }) {
                chosen += audio.between(span.start, minOf(span.end, span.start + PRINT_MS))
                length += span.length
                if (length >= PRINT_MS) break
            }
            val all = FloatArray(chosen.sumOf { it.size })
            var at = 0
            for (part in chosen) { part.copyInto(all, at); at += part.size }
            return VoicePiece(spans, tools.print(all))
        }

        /** The labels of a service start again in every part, so the voices of two parts still have to be compared. */
        private fun labelled(part: List<Heard>): List<VoicePiece> =
            part.groupBy { it.speaker }.values.map { said -> piece(said.map { Span(it.start, it.end) }) }

        private suspend fun timed(): List<List<Heard>>? {
            val parts = quietCuts(audio, ear.hearing.longestMs, minOf(ear.hearing.longestMs / 4, 60_000))
            val plan = "timed ${ear.id} $clean ${meeting.expected} ${parts.size}"
            if (progress.plan != plan) progress = progress.copy(plan = plan, heard = emptyList())
            val sound = File(files.folder(id), "part.m4a")
            try {
                for (index in progress.heard.size until parts.size) {
                    report(Working(Stage.TEXT, index.toFloat() / parts.size))
                    alive()
                    val part = parts[index]
                    encode(clear, sound, part.first, part.last, alive)
                    val heard = ear.timed(sound, meeting.expected) ?: return null
                    keep(progress.copy(heard = progress.heard + listOf(heard.map { it.copy(start = it.start + part.first, end = minOf(it.end + part.first, part.last)) })))
                }
            } finally {
                sound.delete()
            }
            return progress.heard
        }

        private suspend fun texts(turns: List<Turn>): List<Turn> = coroutineScope {
            val plan = "text ${ear.id} $clean ${turns.hashCode()}"
            if (progress.plan != plan) progress = progress.copy(plan = plan, heard = emptyList())
            var next = progress.heard.size
            while (next < turns.size) {
                report(Working(Stage.TEXT, next.toFloat() / turns.size))
                alive()
                val now = turns.subList(next, minOf(next + ear.parallel, turns.size))
                val heard = now.map { turn ->
                    // A little more on both sides, because the first and last sound of a word are easily lost.
                    val samples = clear.between(maxOf(0, turn.start - EDGE_MS), turn.end + EDGE_MS)
                    async { listOf(Heard(turn.start, turn.end, ear.text(samples))) }
                }.awaitAll()
                next += now.size
                progress = progress.copy(heard = progress.heard + heard)
                if (clock() - saved > SAVE_MS || saved == Long.MIN_VALUE) {
                    saved = clock()
                    keep(progress)
                }
            }
            turns.mapIndexed { index, turn -> turn.copy(text = progress.heard[index].first().text) }
        }

        private fun keep(now: Progress) {
            progress = now
            files.progress(id, now)
        }

        private fun finish(turns: List<Turn>, groups: List<List<VoicePiece>>) {
            val speaks = turns.mapNotNull { it.person }.toSet()
            val prints = groups.map { averagePrint(it) }
            // Who already had a name in this recording keeps it, also if everything is written down again.
            val before = files.prints(id)
            val named = meeting.people.filter { one -> one.name.isNotEmpty() && known.none { it.name == one.name } }.mapNotNull { one -> before[one.id]?.let { KnownVoice("", one.name, it) } }
            val names = recognize(prints, known + named)
            val people = groups.indices.map { it + 1 }.filter { it in speaks }.map { Person(it, names[it - 1]?.name.orEmpty(), names[it - 1]?.id?.ifEmpty { null }) }
            files.change(id) { it.copy(state = MeetingState.DONE, problem = null, people = people, turns = turns, writtenBy = ear.name).withSpokenNames() }
            files.prints(id, people.mapNotNull { person -> prints[person.id - 1]?.let { person.id to it } }.toMap())
        }
    }

    private companion object {
        const val PART_MS = 300_000L
        const val TURN_MS = 30_000L
        const val PRINT_MS = 30_000L
        const val SAMPLE_MS = 20_000L
        const val EDGE_MS = 150L
        const val SAVE_MS = 4_000L
    }
}
