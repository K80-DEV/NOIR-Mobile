package com.newoether.agora.meeting

import com.newoether.agora.ears.EarsMicrophone
import com.newoether.agora.ears.VoiceSense
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Adds [more] at the end. Meanwhile the user may have said that two are one person, or taken the last passage away from someone. */
internal fun Meeting.continued(more: List<Turn>): Meeting {
    val same = corrections.filter { it.same }.associate { it.from to it.to }
    val mine = more.map { turn ->
        var person = turn.person
        repeat(same.size) { person = same[person] ?: person }
        turn.copy(person = person)
    }
    val all = turns.dropLast(1) + joinTurns(turns.takeLast(1) + mine)
    val missing = all.mapNotNull { it.person }.distinct() - people.map { it.id }.toSet()
    return copy(turns = all, people = people + missing.map { Person(it) })
}

/**
 * Writes along while a meeting is still being recorded, one short part after the other. What it wrote is never touched
 * again, so the user can correct names and words at once, and what comes later follows those corrections.
 *
 * Measured with the same ten speakers as in [groupVoices]: parts of 20 seconds, each voice compared with those heard
 * before, found all ten and were as often right as the slow way with parts of five minutes.
 */
internal class LiveWriter(
    private val files: MeetingFiles,
    private val id: String,
    private val ear: Ear,
    private val by: VoicesBy,
    private val tools: VoiceTools?,
    private val noise: NoiseTool?,
    private val known: () -> List<KnownVoice>,
    private val fix: (String) -> String,
    private val encode: (WavAudio, File, Long, Long, () -> Unit) -> Unit,
    /** Whether anybody speaks. If given, parts without a voice are skipped, which saves battery over hours. */
    private val voice: VoiceSense? = null,
) : AutoCloseable {
    private class Voice(var print: FloatArray, var heardMs: Long)

    private val voices = HashMap<Int, Voice>()
    private var usesTimes = ear.hearing.hearing != Hearing.TEXT
    private var prepared = false
    private var sameFrom = HEARD_BEFORE

    init { files.prints(id).forEach { (person, print) -> voices[person] = Voice(print, FULL_MS) } }

    /** How far it is, in milliseconds from the start. */
    var done: Long = files.progress(id).live ?: 0
        private set

    /** Writes down the next part if enough was said, and says whether it did. With [last], everything that is left counts. */
    suspend fun step(last: Boolean): Boolean {
        if (files.find(id) == null) return false
        val context = currentCoroutineContext()
        // Opened anew each time, because the file grows.
        WavAudio(files.wav(id)).use { audio ->
            val waiting = audio.durationMs - done
            if (waiting <= 0 || !last && waiting < PART_MS + SEARCH_MS) return false
            val end = if (waiting <= PART_MS + SEARCH_MS && last) audio.durationMs else cut(audio, minOf(waiting, if (waiting > LATE_MS) LATE_MS else PART_MS + SEARCH_MS))
            val part = audio.between(done, end)
            if (voice != null && !voice.isIn(part)) {
                done = end
                files.progress(id, Progress(live = done))
                return true
            }
            if (!prepared) { ear.prepare(part); (tools as? VoiceSeparator)?.measureOnce(part); prepared = true }
            context.ensureActive()
            learnNewPeople(audio)
            val turns = write(audio, part, end) { context.ensureActive() }
            context.ensureActive()
            // The text and how far it goes belong together. Both are small, and the text comes first: a part twice is better than one missing.
            files.change(id) { it.continued(turns).copy(writtenBy = ear.name).withSpokenNames() }
            files.prints(id, voices.mapValues { it.value.print })
            done = end
            files.progress(id, Progress(live = done))
            return true
        }
    }

    private fun cut(audio: WavAudio, length: Long): Long {
        val from = done + length - SEARCH_MS
        return quietest(audio.shorts(from * PER_MS, (SEARCH_MS * PER_MS).toInt())) + from
    }

    private suspend fun write(audio: WavAudio, part: FloatArray, end: Long, alive: () -> Unit): List<Turn> {
        val clear = noise?.clean(part) ?: part
        if (usesTimes) {
            val heard = timed(clear, alive)
            if (heard != null) {
                val labels = by == VoicesBy.AUTO && heard.any { it.speaker != null }
                val said = if (labels) heard.groupBy { it.speaker }.values.map { group -> group.map { Span(it.start, it.end) } }
                    else if (by == VoicesBy.NOBODY || tools == null) emptyList() else tools.separate(part)
                return assign(heard, turnsOf(said, part, Long.MAX_VALUE)).map { it.copy(start = it.start + done, end = minOf(it.end + done, end), text = fix(it.text!!)) }
            }
            usesTimes = false
        }
        val turns = (if (by == VoicesBy.NOBODY || tools == null) emptyList() else turnsOf(tools.separate(part), part, TURN_MS))
            // Without voices the whole part is one piece. Models hear by themselves if there is nothing in it.
            .ifEmpty { if (tools == null || by == VoicesBy.NOBODY) listOf(Turn(0, end - done)) else emptyList() }
        return turns.mapNotNull { turn ->
            alive()
            val from = (maxOf(0, turn.start - EDGE_MS) * PER_MS).toInt()
            val to = minOf(clear.size.toLong(), (turn.end + EDGE_MS) * PER_MS).toInt()
            val text = if (to > from) fix(ear.text(clear.copyOfRange(from, to))) else ""
            if (text.isBlank()) null else Turn(turn.start + done, turn.end + done, turn.person, text)
        }
    }

    private suspend fun timed(samples: FloatArray, alive: () -> Unit): List<Heard>? {
        val wav = File(files.folder(id), "live.wav").apply { delete() }
        val sound = File(files.folder(id), "live.m4a")
        try {
            WavWriter(wav).use { it.write(ShortArray(samples.size) { i -> (samples[i].coerceIn(-1f, 1f) * 32767).toInt().toShort() }, samples.size) }
            WavAudio(wav).use { encode(it, sound, 0, it.durationMs, alive) }
            return ear.timed(sound, null)
        } finally {
            wav.delete()
            sound.delete()
        }
    }

    private fun turnsOf(said: List<List<Span>>, part: FloatArray, longestMs: Long): List<Turn> {
        val byPerson = said.map { spans -> VoicePiece(spans, tools?.print(soundOf(part, spans))) }.sortedByDescending { it.length }
            .map { piece -> person(piece) to piece }
        // The number is the one of the person, not the place in a list.
        val turns = turnsOf(byPerson.map { listOf(it.second) }, longestMs)
        return turns.map { turn -> turn.copy(person = byPerson[turn.person!! - 1].first) }
    }

    private fun soundOf(part: FloatArray, spans: List<Span>): FloatArray {
        val pieces = spans.map { part.copyOfRange((it.start * PER_MS).toInt().coerceIn(0, part.size), (it.end * PER_MS).toInt().coerceIn(0, part.size)) }
        val all = FloatArray(pieces.sumOf { it.size })
        var at = 0
        for (piece in pieces) { piece.copyInto(all, at); at += piece.size }
        return all
    }

    /** Someone heard before, someone the user had NOIR remember, or somebody new. */
    private fun person(piece: VoicePiece): Int {
        val near = piece.print?.let { print -> voices.maxByOrNull { likeness(it.value.print, print) } }
        val alike = near?.let { likeness(it.value.print, piece.print) } ?: 0f
        if (near != null && (alike >= sameFrom || piece.length < CLEAR_MS)) {
            if (piece.length >= 1_500) {
                val voice = near.value
                voice.print = averagePrint(listOf(VoicePiece(listOf(Span(0, voice.heardMs.coerceAtMost(FULL_MS))), voice.print), piece)) ?: voice.print
                voice.heardMs += piece.length
            }
            return near.key
        }
        val known = piece.print?.let { print -> recognize(listOf(print), known()).first() }
        var id = 0
        files.change(this.id) { meeting ->
            id = maxOf(meeting.newPerson(), (voices.keys.maxOrNull() ?: 0) + 1)
            meeting.copy(people = meeting.people + Person(id, known?.name.orEmpty(), known?.id))
        }
        piece.print?.let { voices[id] = Voice(it, piece.length) }
        return id
    }

    /** The user can say that a passage was somebody else, or that two are one person. From then on that is what counts. */
    private fun learnNewPeople(audio: WavAudio) {
        val meeting = files.find(id) ?: return
        val print = { start: Long, end: Long -> tools?.print(audio.between(start, end)) }
        val corrections = measured(meeting.corrections, voices.mapValues { it.value.print }, print)
        for ((old, new) in meeting.corrections zip corrections) {
            // What was somebody else's belongs to the right voice from now on.
            if (old != new) voices[new.to]?.let { voice -> print(new.start, new.end)?.let { voice.print = averagePrint(listOf(VoicePiece(listOf(Span(0, voice.heardMs)), voice.print), VoicePiece(listOf(Span(new.start, new.end)), it))) ?: voice.print } }
        }
        if (corrections != meeting.corrections) files.change(id) { now -> now.copy(corrections = corrections + now.corrections.drop(corrections.size)) }
        sameFrom = sameFrom(HEARD_BEFORE, corrections)
        val people = meeting.people.map { it.id }.toSet()
        voices.keys.retainAll(people)
        for (person in people - voices.keys) {
            val turns = meeting.turns.filter { it.person == person }.sortedByDescending { it.end - it.start }.take(3)
            val length = turns.sumOf { it.end - it.start }
            if (length < 1_000) continue
            val sounds = turns.map { audio.between(it.start, minOf(it.end, it.start + 10_000)) }
            val all = FloatArray(sounds.sumOf { it.size })
            var at = 0
            for (sound in sounds) { sound.copyInto(all, at); at += sound.size }
            tools?.print(all)?.let { voices[person] = Voice(it, length) }
        }
    }

    override fun close() {
        tools?.close()
        noise?.close()
        voice?.close()
    }

    private fun VoiceSense.isIn(part: FloatArray): Boolean {
        forget()
        return (0..part.size - EarsMicrophone.STEP step EarsMicrophone.STEP).any { speaking(part.copyOfRange(it, it + EarsMicrophone.STEP)) }
    }

    companion object {
        const val PART_MS = 20_000L
        private const val SEARCH_MS = 5_000L
        /** A phone that falls behind takes more at once, which is faster. */
        private const val LATE_MS = 120_000L
        private const val TURN_MS = 30_000L
        private const val EDGE_MS = 150L
        private const val CLEAR_MS = 3_000L
        private const val FULL_MS = 30_000L
        private const val HEARD_BEFORE = 0.6f
    }
}
