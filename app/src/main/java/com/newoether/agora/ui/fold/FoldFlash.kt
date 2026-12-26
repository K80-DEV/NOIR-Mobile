package com.newoether.agora.ui.fold

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.newoether.agora.data.FoldFeature
import com.newoether.agora.ui.motion.LocalAgoraMotionPolicy
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin

/** Two edges of light. Outward when the phone opens, towards the hinge when it closes. */
internal enum class FoldMove { OPEN, CLOSE }

internal const val FLASH_MILLIS = 520
private val Red = Color(0xFFFF3B5C)
private val Cyan = Color(0xFF00E5FF)
private val Pink = Color(0xFFFF2D95)

/** Null when nothing about the hinge or the screen changed. [before] is null at the start, which is no movement. */
internal fun foldMove(before: Shape?, now: Shape): FoldMove? = when {
    before == null || !now.foldable -> null
    // From one screen to the other. Turning the phone changes both sides, but not the size.
    before.inner != now.inner -> if (now.inner) FoldMove.OPEN else FoldMove.CLOSE
    now.inner && before.bent != now.bent -> if (now.bent) FoldMove.CLOSE else FoldMove.OPEN
    else -> null
}

/** [inner] is true on the screen that has the hinge. */
internal data class Shape(val foldable: Boolean, val inner: Boolean, val bent: Boolean)

/** A short flash along the hinge when the phone is folded or unfolded. It never takes touches. */
@Composable
internal fun FoldFlash(state: FoldState) {
    if (!foldFeature(FoldFeature.FLASH) || !LocalAgoraMotionPolicy.current.allowSpatialTransitions) return
    val time = remember { Animatable(1f) }
    var last by remember { mutableStateOf<Shape?>(null) }
    var move by remember { mutableStateOf(FoldMove.OPEN) }
    val shape = Shape(state.foldable, state.hinge != null, state.bent)
    LaunchedEffect(shape, state.known) {
        if (!state.known) return@LaunchedEffect
        val change = foldMove(last, shape)
        last = shape
        if (change != null) {
            move = change
            time.snapTo(0f)
        }
        // Also ends one that was cut short by the next movement.
        if (time.value < 1f) time.animateTo(1f, tween((FLASH_MILLIS * (1f - time.value)).toInt(), easing = LinearEasing))
    }
    val window = LocalWindowInfo.current.containerSize
    if (time.value >= 1f) return
    Canvas(Modifier.fillMaxSize().clearAndSetSemantics { }) {
        val hinge = state.hinge
        val vertical = hinge?.vertical ?: (window.width >= window.height)
        val middle = if (hinge == null) 0.5f else if (vertical) (hinge.left + hinge.right) / 2f / window.width else (hinge.top + hinge.bottom) / 2f / window.height
        flash(time.value, move, vertical, middle.coerceIn(0f, 1f))
    }
}

internal fun DrawScope.flash(t: Float, move: FoldMove, vertical: Boolean, middle: Float) {
    val length = if (vertical) size.width else size.height
    val across = if (vertical) size.height else size.width
    val center = length * middle
    val gone = 1f - (1f - t).pow(3)
    val way = if (move == FoldMove.OPEN) gone else 1f - gone
    val fade = (1f - t).coerceIn(0f, 1f)

    /** [from] and [to] lie along the way, [start] and [end] along the hinge. */
    fun bar(from: Float, to: Float, start: Float, end: Float, color: Color) {
        val low = minOf(from, to)
        val area = Size(abs(to - from), end - start)
        if (vertical) drawRect(color, Offset(low, start), area, blendMode = BlendMode.Screen)
        else drawRect(color, Offset(start, low), Size(area.height, area.width), blendMode = BlendMode.Screen)
    }

    // The hinge itself lights up.
    val glow = 90.dp.toPx() * (0.4f + 0.6f * fade)
    val colors = listOf(Color.Transparent, Red.copy(alpha = 0.55f * fade), Color.Transparent)
    if (vertical) drawRect(Brush.horizontalGradient(colors, center - glow, center + glow), blendMode = BlendMode.Screen)
    else drawRect(Brush.verticalGradient(colors, center - glow, center + glow), blendMode = BlendMode.Screen)
    bar(center - 1.dp.toPx(), center + 1.dp.toPx(), 0f, across, Color.White.copy(alpha = 0.8f * fade))

    // Two edges, each with a cyan and a pink copy that are not quite in the same place.
    val split = 5.dp.toPx() * fade
    for (side in listOf(-1f, 1f)) {
        val reach = if (side < 0) center else length - center
        val edge = center + side * reach * way
        val thick = 2.dp.toPx()
        bar(edge - split, edge - split + thick, 0f, across, Cyan.copy(alpha = 0.9f * fade))
        bar(edge + split, edge + split + thick, 0f, across, Pink.copy(alpha = 0.9f * fade))
        val tail = 56.dp.toPx() * if (move == FoldMove.OPEN) -side else side
        bar(edge, edge + tail, 0f, across, Cyan.copy(alpha = 0.10f * fade))
    }

    // Broken pieces of a picture, in new places a few times during the flash.
    val step = floor(t * 7f)
    repeat(9) { i ->
        val a = noise(step * 13f + i)
        val b = noise(step * 7f + i * 3.7f)
        val at = across * a
        val far = (b - 0.5f) * 2f * length * 0.45f * way.coerceIn(0.2f, 1f)
        bar(center + far, center + far + (30f + 90f * a).dp.toPx(), at, at + (2f + 5f * b).dp.toPx(), (if (i % 2 == 0) Cyan else Pink).copy(alpha = 0.55f * fade))
    }
}

private fun noise(x: Float): Float = abs(sin(x * 12.9898f) * 43758.547f) % 1f
