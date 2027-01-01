package com.newoether.agora.ui.fold

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.collectAsState
import com.newoether.agora.viewmodel.SpeechOutputController
import com.newoether.agora.viewmodel.SpeechOutputState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.newoether.agora.data.FoldFeature
import com.newoether.agora.data.FoldSettings
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.MessageSegment
import com.newoether.agora.model.Participant
import com.newoether.agora.model.ToolExecutionStates
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import com.newoether.agora.speech.TtsTextPreprocessor
import kotlinx.coroutines.delay
import com.newoether.agora.viewmodel.FaceMarks
import com.newoether.agora.viewmodel.VoiceChatPhase
import com.newoether.agora.viewmodel.VoiceChatUiState
import kotlin.math.PI
import kotlin.math.sin

/** What the AI does in a text chat. */
internal enum class ChatMood { THINKS, WORKS, WRITES }

internal fun chatMood(message: ChatMessage): ChatMood = when (message.segments.orEmpty().lastOrNull { it.type in setOf("thought", "tool", "answer") }?.type) {
    "tool" -> ChatMood.WORKS
    "answer" -> ChatMood.WRITES
    "thought" -> ChatMood.THINKS
    else -> if (message.text.isBlank()) ChatMood.THINKS else ChatMood.WRITES
}

/** What the AI says itself, see [FaceMarks], else what its words show, else worry about a tool that just failed, else what goes with the work. */
internal fun feelingOf(segments: List<MessageSegment>, text: String?, said: String? = null): Feeling {
    val steps = segments.filter { it.type == "thought" || it.type == "tool" || it.type == "answer" }
    return said?.let(Feeling::of) ?: text?.let(Feeling::shownIn) ?: when {
        steps.lastOrNull { it.type == "tool" }?.toolState == ToolExecutionStates.FAILED -> Feeling.WORRIED
        steps.lastOrNull()?.type == "tool" -> Feeling.FOCUSED
        steps.lastOrNull()?.type == "thought" -> Feeling.THOUGHTFUL
        else -> Feeling.CALM
    }
}

/** Goes along with every request, so that the AI cannot forget it. See [FaceMarks]. */
internal val FEELINGS_NOTE = "The user sees you as a face. Begin every answer with a mark that says how you feel right now, like ${FaceMarks.OPEN} curious], " +
    "and write another one where your feeling changes. Write it exactly like that: square brackets, the word face, a colon and one word from this list, " +
    "without emojis or other formatting. The app hides the marks. Choose from: ${Feeling.entries.joinToString { it.name.lowercase() }}. " +
    "Take what truly fits you and this moment, and calm only when nothing else does. Decide at once, and never think or talk about the marks. " +
    "They do not belong into code, files or tool calls."

internal fun feelingsNote(settings: FoldSettings): String? =
    FEELINGS_NOTE.takeIf { settings.on(FoldFeature.FEELINGS) && (settings.on(FoldFeature.TEXT_FACE) || settings.on(FoldFeature.FACE)) }

/** The feeling of the running or last answer. */
@Composable
internal fun rememberFeeling(messages: List<ChatMessage>): Feeling {
    val said = FaceMarks.of(messages.lastOrNull { it.participant == Participant.MODEL }?.runId)
    return remember(messages, said) { lastFeeling(messages, said) }
}

private fun lastFeeling(messages: List<ChatMessage>, said: String?): Feeling {
    val asked = messages.indexOfLast { it.participant == Participant.USER && it.source == null }
    val answer = messages.drop(asked + 1).filter { it.participant == Participant.MODEL }
    return feelingOf(answer.flatMap { it.segments.orEmpty() }, answer.lastOrNull { it.text.isNotBlank() }?.text ?: answer.lastOrNull()?.answerText(), said)
}

private fun ChatMessage.answerText(): String? = segments?.lastOrNull { it.type == "answer" }?.content

/** Of the answer that came last, for a voice chat. */
internal fun latestFeeling(): Feeling = FaceMarks.latest?.let(Feeling::of) ?: Feeling.CALM

/** Whether the small face takes the place of the dot in text chats. */
@Composable
internal fun showsChatFace(): Boolean = foldFeature(FoldFeature.TEXT_FACE)

/** As tall as the user wants it. */
@Composable
internal fun chatFaceHeight(): Dp = LocalFoldSettings.current.textFaceSize.dp

/** The face at the end of a running answer, with a sign for what it does right now. */
@Composable
internal fun ChatFace(message: ChatMessage, height: Dp, modifier: Modifier = Modifier) {
    val said = FaceMarks.of(message.runId)
    val feeling = remember(message.segments, message.text, said) { feelingOf(message.segments.orEmpty(), message.text.ifBlank { message.answerText() }, said) }
    ChatFace(chatMood(message), feeling, height, modifier)
}

@Composable
internal fun ChatFace(mood: ChatMood, feeling: Feeling, height: Dp, modifier: Modifier = Modifier) {
    val time = rememberFaceTime()
    val writes = remember { List(5) { 0.25f } }
    val voice = VoiceChatUiState(
        phase = when (mood) { ChatMood.THINKS -> VoiceChatPhase.THINKING; ChatMood.WORKS -> VoiceChatPhase.LISTENING; ChatMood.WRITES -> VoiceChatPhase.AI_SPEAKING },
        spectrumBars = writes,
    )
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        NoirFace(voice, Modifier.size(height * 1.25f, height), feeling = feeling, time = time)
        Crossfade(mood, animationSpec = tween(220), label = "mood") { MoodSign(it, time, Modifier.size(height * 0.75f)) }
    }
}

/**
 * What the face shows from which spoken letter on. With marks of the AI, [places], it is those. Otherwise emojis and
 * telling words count for the sentence that they are in.
 */
internal fun spokenFeelings(text: String, places: List<Pair<Int, String>>): List<Pair<Int, Feeling>> {
    val said = places.mapNotNull { (at, name) -> Feeling.of(name)?.let { at to it } }.ifEmpty {
        SENTENCE.findAll(text).mapNotNull { sentence -> Feeling.shownIn(sentence.value)?.let { sentence.range.first to it } }.toList()
    }
    return listOf(0 to (said.firstOrNull()?.takeIf { it.first == 0 }?.second ?: Feeling.CALM)) +
        said.map { (at, feeling) -> TtsTextPreprocessor.prepareForSpeech(text.substring(0, at)).count(Char::isLetterOrDigit) to feeling }
}

/** Up to its end, with the emojis that follow it. */
private val SENTENCE = Regex("[^.!?。！？\\n]+[.!?。！？]*[^\\p{L}\\p{N}]*")

/** While [message] is read aloud, the face says it: it thinks until the voice is ready, and its mouth follows the sound. */
@Composable
internal fun ColumnScope.SpeakingFace(message: ChatMessage, text: String, output: SpeechOutputController?, state: SpeechOutputState) {
    val speaks = output != null && state.activeMessageId == message.id
    AnimatedVisibility(speaks, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
        val time = rememberFaceTime()
        val levels = output?.levels?.collectAsState()?.value
        val part by (output?.spoken ?: return@AnimatedVisibility).collectAsState()
        val feelings = remember(message.id, text) { spokenFeelings(text, FaceMarks.places(message.runId, text)) }
        val feeling by produceState(feelings.first().second, feelings, part) {
            while (true) {
                val letter = part?.letter() ?: 0
                value = feelings.last { it.first <= letter }.second
                delay(150)
            }
        }
        // Without the sound itself, a mouth that moves like one that speaks.
        val bars = levels ?: List(5) { (0.35f + 0.35f * sin(time.value * 150f + it)) * (0.6f + 0.4f * sin(time.value * 37f)) }
        val voice = VoiceChatUiState(if (state is SpeechOutputState.Loading) VoiceChatPhase.THINKING else VoiceChatPhase.AI_SPEAKING, spectrumBars = bars)
        NoirFace(voice, Modifier.padding(top = 12.dp).size(148.dp, 128.dp), feeling = feeling, time = time)
    }
}

/** Rising bubbles for thinking, a turning ring for work, a line that writes itself for text. */
@Composable
private fun MoodSign(mood: ChatMood, time: State<Float>, modifier: Modifier) {
    val colors = faceColors(LocalFoldSettings.current.faceColor)
    Canvas(modifier) {
        val unit = size.minDimension
        val now = time.value
        when (mood) {
            ChatMood.THINKS -> repeat(3) { i ->
                val rise = (now * 4 + i / 3f) % 1f
                drawCircle(colors.left.copy(alpha = sin(rise * PI.toFloat())), unit * (0.06f + 0.07f * rise),
                    Offset(unit * (0.2f + 0.5f * rise), unit * (0.85f - 0.7f * rise)))
            }
            ChatMood.WORKS -> repeat(3) { i ->
                drawArc(colors.left, now * 6 * 360f + i * 120f, 70f, false, Offset(unit * 0.22f, unit * 0.22f), Size(unit * 0.56f, unit * 0.56f),
                    style = Stroke(unit * 0.12f, cap = StrokeCap.Round))
            }
            ChatMood.WRITES -> {
                val round = now * 5 % 1f
                val end = unit * (0.12f + 0.62f * round)
                drawLine(colors.main, Offset(unit * 0.12f, unit * 0.62f), Offset(end, unit * 0.62f), unit * 0.09f, StrokeCap.Round)
                drawRoundRect(colors.left, Offset(end + unit * 0.08f, unit * 0.32f), Size(unit * 0.1f, unit * 0.4f), CornerRadius(unit * 0.05f))
            }
        }
    }
}
