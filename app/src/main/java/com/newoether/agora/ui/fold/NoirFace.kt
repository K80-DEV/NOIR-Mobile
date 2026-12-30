package com.newoether.agora.ui.fold

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.material3.MaterialTheme
import com.newoether.agora.data.FaceColor
import com.newoether.agora.data.FaceKind
import com.newoether.agora.ui.motion.LocalNoirMotionPolicy
import com.newoether.agora.viewmodel.VoiceChatPhase
import com.newoether.agora.viewmodel.VoiceChatUiState
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlinx.coroutines.delay

/** [open] is how far the eyes are open, [look] where they look from -1 to 1, [mouth] how wide each part of the mouth is. */
internal data class FaceLook(
    val open: Float, val look: Float, val mouth: List<Float>,
    /** The movement of the head that comes from listening, thinking or speaking, in degrees. */
    val sway: Float = 0f,
    val muted: Boolean = false,
    /** Whether it is at work. The friend of a character then reads along. */
    val works: Float = 0f,
    val expression: Expression = Expression(),
) {
    val smile get() = expression.smile
    val brow get() = expression.brow
    val raised get() = expression.raised
    val tilt get() = (sway + expression.tilt).coerceIn(-8f, 8f)
}

/** How much the face listens, thinks, speaks or rests. On the way from one to the other it does a bit of both. */
internal data class FacePhase(val listens: Float, val thinks: Float, val speaks: Float, val rests: Float) {
    companion object {
        fun of(voice: VoiceChatUiState): FacePhase = when {
            voice.isMuted -> FacePhase(0f, 0f, 0f, 1f)
            voice.phase == VoiceChatPhase.LISTENING -> FacePhase(1f, 0f, 0f, 0f)
            voice.phase == VoiceChatPhase.THINKING -> FacePhase(0f, 1f, 0f, 0f)
            voice.phase == VoiceChatPhase.AI_SPEAKING -> FacePhase(0f, 0f, 1f, 0f)
            else -> FacePhase(0f, 0f, 0f, 1f)
        }
    }
}

/** [time] runs from 0 to 1 again and again, once every [FACE_LOOP_MILLIS]. */
internal fun faceLook(voice: VoiceChatUiState, time: Float, phase: FacePhase = FacePhase.of(voice)): FaceLook {
    val whole = (phase.listens + phase.thinks + phase.speaks + phase.rests).coerceAtLeast(0.01f)
    val thinks = phase.thinks / whole
    val speaks = phase.speaks / whole
    val listens = phase.listens / whole
    val sway = sin(time * 4f * PI.toFloat())
    return FaceLook(
        open = listens + thinks * 0.45f + speaks * 0.85f + phase.rests / whole * 0.08f,
        look = thinks * sin(time * 6f * PI.toFloat()),
        mouth = voice.spectrumBars.map { it.coerceIn(0f, 1f) * speaks },
        sway = thinks * (3f + sway * 2f) + speaks * sway * 1.5f - listens * 2f,
        muted = voice.isMuted, works = thinks,
    )
}

/** 1 most of the time. Two short blinks per round, not evenly spread, so that it does not look like a clock. */
internal fun blink(time: Float): Float {
    val at = listOf(0.31f, 0.78f).firstOrNull { time in it..(it + BLINK) } ?: return 1f
    return 1f - sin((time - at) / BLINK * PI.toFloat())
}

private const val BLINK = 0.03f

/**
 * Read it while drawing only, so that nothing is put together anew for every picture. It follows the clock, so a face
 * that moves to another place of the screen goes on where it was.
 */
@Composable
internal fun rememberFaceTime(
    /** Whether it hears or speaks right now. Otherwise it moves so little that fewer pictures are enough. */
    busy: Boolean = false,
): State<Float> {
    val moves = LocalNoirMotionPolicy.current.allowSpatialTransitions
    val pause by rememberUpdatedState(if (busy) BUSY_PAUSE_MILLIS else CALM_PAUSE_MILLIS)
    return produceState(0f, moves) {
        if (moves) while (true) {
            withInfiniteAnimationFrameMillis { value = (it % FACE_LOOP_MILLIS) / FACE_LOOP_MILLIS.toFloat() }
            // Between two pictures nothing runs at all. That leaves the processor to music, a voice or a model on this phone.
            delay(pause)
        } else value = 0f
    }
}

internal const val FACE_LOOP_MILLIS = 6_000
/** With the wait for the next refresh of the screen, about 30 and 20 pictures a second. */
private const val BUSY_PAUSE_MILLIS = 26L
private const val CALM_PAUSE_MILLIS = 44L
private const val CHANGE_MILLIS = 480
private const val HOLD_MILLIS = 1_400L

/** The main colour, and the two that show at its edges. */
internal data class FaceColors(val main: Color, val left: Color, val right: Color)

@Composable
internal fun faceColors(color: FaceColor): FaceColors = when (color) {
    FaceColor.NEON -> FaceColors(Color(0xFFFF3B5C), Color(0xFF00E5FF), Color(0xFFFF2D95))
    FaceColor.THEME -> MaterialTheme.colorScheme.let { FaceColors(it.primary, it.secondary, it.tertiary) }
    FaceColor.ICE -> FaceColors(Color(0xFF00E5FF), Color(0xFF7C4DFF), Color(0xFF18FFFF))
    FaceColor.TERMINAL -> FaceColors(Color(0xFF39FF6A), Color(0xFF00B248), Color(0xFFB9F6CA))
}

/** The AI in a conversation: two eyes and a voice, drawn in neon. Its state is also told in words next to it. */
@Composable
internal fun NoirFace(
    voice: VoiceChatUiState,
    modifier: Modifier = Modifier,
    kind: FaceKind = LocalFoldSettings.current.face,
    color: FaceColor = LocalFoldSettings.current.faceColor,
    feeling: Feeling = Feeling.CALM,
    time: State<Float> = rememberFaceTime(FacePhase.of(voice).let { it.listens > 0f || it.speaks > 0f }),
    /** One that is not the chosen one, for a list. */
    character: FaceCharacter? = null,
) {
    val colors = faceColors(color)
    val picture = if (kind == FaceKind.PICTURE) rememberFacePicture(LocalFoldSettings.current.facePicture) else null
    val moves = LocalNoirMotionPolicy.current.allowSpatialTransitions
    val change = tween<Float>(if (moves) CHANGE_MILLIS else 0, easing = FastOutSlowInEasing)
    val now = FacePhase.of(voice)
    val listens by animateFloatAsState(now.listens, change, label = "listens")
    val thinks by animateFloatAsState(now.thinks, change, label = "thinks")
    val speaks by animateFloatAsState(now.speaks, change, label = "speaks")
    val rests by animateFloatAsState(now.rests, change, label = "rests")
    // From whatever the face shows right now to the new feeling.
    val part = remember { Animatable(1f) }
    var from by remember { mutableStateOf(feeling.expression) }
    var shownFeeling by remember { mutableStateOf(feeling) }
    var lastSign by remember { mutableStateOf<FaceSign?>(null) }
    var changedAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(feeling) {
        if (shownFeeling == feeling) return@LaunchedEffect
        // An answer that is being written can change its mood quickly. A face that follows every word looks nervous.
        val since = withFrameMillis { it } - changedAt
        if (moves && changedAt != 0L && since in 0 until HOLD_MILLIS) delay(HOLD_MILLIS - since)
        from = from.toward(shownFeeling.expression, part.value)
        lastSign = shownFeeling.sign
        part.snapTo(0f)
        shownFeeling = feeling
        changedAt = withFrameMillis { it }
        part.animateTo(1f, change)
    }
    val levels = remember { mutableListOf<Float>() }
    val levelsAt = remember { floatArrayOf(-1f) }
    fun look(): FaceLook {
        val shown = from.toward(shownFeeling.expression, part.value)
        val look = faceLook(voice, time.value, FacePhase(listens, thinks, speaks, rests))
        // The voice comes in steps. The mouth glides from one to the next.
        if (levels.size != look.mouth.size) { levels.clear(); levels += look.mouth }
        // It can be drawn more than once at the same time, see [glitch].
        if (levelsAt[0] != time.value) look.mouth.forEachIndexed { i, level -> levels[i] += (level - levels[i]) * if (moves) 0.5f else 1f }
        levelsAt[0] = time.value
        // It blinks while it changes, as people do.
        val lids = if (moves && part.value < 1f) 1f - 0.85f * sin(part.value * PI.toFloat()) else 1f
        return look.copy(open = (look.open * shown.eyes * lids * blink(time.value)).coerceAtLeast(0.08f), mouth = levels.toList(), expression = shown)
    }
    /** The old sign shrinks away before the new one grows. Too small to see in a line of text. */
    fun DrawScope.sign(side: Float) {
        if (side < 100.dp.toPx()) return
        val sign = shownFeeling.sign
        val size = if (sign == lastSign) 1f else abs(part.value * 2f - 1f)
        val shown = if (part.value < 0.5f) lastSign else sign
        if (shown != null) sign(shown, time.value, side, colors, size)
    }
    val disturbed = modifier.glitch({ time.value }) { if (moves) from.toward(shownFeeling.expression, part.value).glitch else 0f }
    if (picture != null) {
        PictureFace(picture, ::look, colors, time, disturbed)
        return
    }
    val read = if (kind != FaceKind.CHARACTER) null else if (character != null) 0L to character else rememberCharacter(LocalFoldSettings.current.faceCharacter).value
    if (kind == FaceKind.CHARACTER && (read == null || read.second != null)) {
        val puppet = remember(read?.second) { read?.second?.let(::CharacterPuppet) }
        Canvas(disturbed.clearAndSetSemantics { }) {
            puppet?.draw(this, look(), time.value, close = size.minDimension < 80.dp.toPx())
            if (puppet != null) sign(size.minDimension * 0.92f)
        }
        return
    }
    Canvas(disturbed.clearAndSetSemantics { }) {
        look().let { rotate(it.tilt) { face(kind, colors, it, time.value) } }
        sign(minOf(size.width, size.height * 1.25f))
    }
}

internal fun DrawScope.face(kind: FaceKind, colors: FaceColors, look: FaceLook, time: Float) {
    // As large as fits, with the shape of a face and not of the space it has.
    val unit = minOf(size.width / 3f, size.height / 2.4f)
    val middle = center.copy(y = center.y + sin(time * 4f * PI.toFloat()) * unit * 0.02f)
    // Slightly shifted copies in two colours, like a picture tube that is not adjusted well.
    val split = unit * 0.025f
    drawFace(kind, look, unit, middle.copy(x = middle.x - split), colors.left.copy(alpha = 0.55f), time)
    drawFace(kind, look, unit, middle.copy(x = middle.x + split), colors.right.copy(alpha = 0.55f), time)
    drawFace(kind, look, unit, middle, colors.main, time, glow = true)
}

private const val GLOW = 0.18f

private fun DrawScope.drawFace(kind: FaceKind, look: FaceLook, unit: Float, middle: Offset, color: Color, time: Float, glow: Boolean = false) {
    val line = Stroke(unit * 0.07f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val eyes = middle.y - unit * 0.35f
    val open = look.open.coerceIn(0.08f, 1f)

    fun openOf(side: Float) = if (side > 0) (open * (1f - look.expression.wink)).coerceAtLeast(0.08f) else open

    /** A filled part with a soft edge. */
    fun part(x: Float, y: Float, width: Float, height: Float) {
        val edge = unit * 0.06f
        val round = minOf(width, height) / 2
        if (glow) drawRoundRect(color.copy(alpha = GLOW), Offset(x - width / 2 - edge, y - height / 2 - edge),
            Size(width + edge * 2, height + edge * 2), CornerRadius(round + edge))
        drawRoundRect(color, Offset(x - width / 2, y - height / 2), Size(width, height), CornerRadius(round))
    }

    when (kind) {
        // The picture may be gone after an import on another phone.
        FaceKind.EYES, FaceKind.PICTURE, FaceKind.CHARACTER -> for (side in listOf(-1f, 1f)) {
            part(middle.x + side * unit * 0.55f + look.look * unit * 0.16f, eyes, unit * 0.34f, unit * 0.62f * openOf(side))
        }
        FaceKind.VISOR -> {
            // One band with a light that wanders while it thinks.
            drawRoundRect(color.copy(alpha = 0.35f), Offset(middle.x - unit * 1.05f, eyes - unit * 0.2f), Size(unit * 2.1f, unit * 0.4f), CornerRadius(unit * 0.2f), style = line)
            part(middle.x + look.look * unit * 0.6f, eyes, unit * (0.5f + 1.1f * open), unit * 0.16f)
        }
        FaceKind.ROBOT -> for (side in listOf(-1f, 1f)) {
            val x = middle.x + side * unit * 0.55f
            drawCircle(color, unit * 0.36f, Offset(x, eyes), style = line)
            part(x + look.look * unit * 0.14f, eyes, unit * 0.3f, unit * 0.3f * openOf(side))
        }
        FaceKind.CAT -> for (side in listOf(-1f, 1f)) {
            part(middle.x + side * unit * 0.5f + look.look * unit * 0.1f, eyes + unit * 0.1f, unit * 0.2f, unit * 0.5f * openOf(side))
            val ear = Path().apply {
                moveTo(middle.x + side * unit * 0.95f, eyes - unit * 0.15f)
                lineTo(middle.x + side * unit * 0.85f, eyes - unit * 0.75f)
                lineTo(middle.x + side * unit * 0.4f, eyes - unit * 0.42f)
            }
            drawPath(ear, color, style = line)
            for (tilt in listOf(-0.08f, 0.08f)) drawLine(
                color, Offset(middle.x + side * unit * 0.85f, middle.y + unit * (0.42f + tilt)),
                Offset(middle.x + side * unit * 1.3f, middle.y + unit * (0.42f + tilt * 3)), unit * 0.04f, StrokeCap.Round,
            )
        }
    }

    if (glow) for (side in listOf(-1f, 1f)) {
        val cheek = Offset(middle.x + side * unit * 0.95f, middle.y + unit * 0.2f)
        if (look.expression.blush > 0f) drawOval(BLUSH.copy(alpha = 0.45f * look.expression.blush), cheek - Offset(unit * 0.22f, unit * 0.1f), Size(unit * 0.44f, unit * 0.2f))
        if (look.expression.tear > 0f && side < 0) (time * 2 % 1f).let { way ->
            drop(Offset(middle.x - unit * 0.55f, eyes + unit * (0.5f + 0.7f * way)), unit * 0.16f, TEAR.copy(alpha = look.expression.tear * (1f - way * way)))
        }
    }
    if (look.brow != 0f || look.raised > 0.2f || look.expression.arch > 0f) for (side in listOf(-1f, 1f)) {
        // Between the ears of a cat there is less room.
        val cat = kind == FaceKind.CAT
        val x = middle.x + side * unit * if (cat) 0.42f else 0.55f
        val y = eyes - unit * ((if (cat) 0.3f else 0.52f) + look.raised.coerceAtLeast(0f) * 0.1f + if (side > 0) look.expression.arch * 0.16f else 0f)
        val reach = if (cat) 0.16f else 0.24f
        val slant = look.brow * unit * 0.13f
        drawLine(color, Offset(x - side * unit * reach, y + slant), Offset(x + side * unit * reach, y - slant), unit * 0.07f, StrokeCap.Round)
    }

    // An open mouth of surprise grows out of the line.
    val round = if (look.smile > 0f) 0f else ((look.raised - 0.6f) / 0.4f).coerceIn(0f, 1f) * (1f - (look.mouth.maxOrNull() ?: 0f) * 4f).coerceIn(0f, 1f)
    if (round > 0.05f) {
        drawOval(color, Offset(middle.x - unit * (0.65f - 0.45f * round), middle.y + unit * (0.55f - 0.23f * round)), Size(unit * (1.3f - 0.9f * round), unit * 0.46f * round), style = line)
        return
    }
    val width = unit * if (kind == FaceKind.CAT) 0.7f else 1.3f
    val left = middle.x - width / 2
    val mouth = middle.y + unit * 0.55f
    val parts = look.mouth.ifEmpty { listOf(0f) }
    /** The corners go up for a smile, the middle goes down. */
    fun bent(x: Float): Float = ((x - middle.x) / (width / 2)).let { mouth + look.smile * unit * 0.16f * (1f - 2f * it * it) }
    // A wave along a bent line gets hard to read, so it is a small one there.
    val swing = unit * 0.8f * (1f - 0.65f * abs(look.smile))
    val path = Path().apply {
        moveTo(left, bent(left))
        val step = width / (parts.size * 2)
        parts.forEachIndexed { i, level ->
            val x = left + step * 2 * i
            quadraticTo(x + step, bent(x + step) + level * swing * if (i % 2 == 0) -1f else 1f, x + step * 2, bent(x + step * 2))
        }
    }
    if (glow) drawPath(path, color.copy(alpha = GLOW), style = Stroke(unit * 0.18f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawPath(path, color, style = line)
}
