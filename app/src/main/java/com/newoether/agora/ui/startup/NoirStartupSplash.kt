package com.newoether.agora.ui.startup

import android.content.Intent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.ui.theme.MonoFamily
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

internal const val STARTUP_SPLASH_MILLIS = 1_250

private val Red = Color(0xFFFF3B5C)
private val Cyan = Color(0xFF00E5FF)
private val Pink = Color(0xFFFF2D95)
private const val LETTERS = "NOIR"
private const val SCRAMBLE = "X0#/7Z1<K"

/**
 * Only a launch from the home screen plays it; shares, notifications and links open directly.
 * Extras are ignored because some launchers add their own.
 */
internal fun isPlainLauncherStart(intent: Intent?): Boolean =
    intent?.action == Intent.ACTION_MAIN &&
        intent.hasCategory(Intent.CATEGORY_LAUNCHER) &&
        intent.data == null

/**
 * Covers [content] with a short NOIR intro while it loads underneath. Playing it never delays
 * loading, and a tap skips it.
 */
@Composable
internal fun NoirStartupSplash(enabled: Boolean, content: @Composable () -> Unit) {
    var playing by rememberSaveable { mutableStateOf(enabled) }
    Box(Modifier.fillMaxSize()) {
        content()
        if (playing) SplashOverlay(onFinished = { playing = false })
    }
}

@Composable
private fun SplashOverlay(onFinished: () -> Unit) {
    val finish by rememberUpdatedState(onFinished)
    val time = remember { Animatable(0f) }
    val measurer = rememberTextMeasurer()
    val background = colorResource(R.color.noir_launcher_background)
    // Sized in dp so a large system font cannot push the mark off the screen.
    val wordSize = with(LocalDensity.current) { 34.dp.toSp() }
    LaunchedEffect(Unit) {
        val seconds = STARTUP_SPLASH_MILLIS / 1000f
        time.animateTo(seconds, tween(STARTUP_SPLASH_MILLIS, easing = LinearEasing))
        finish()
    }
    Canvas(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = 1f - progress(time.value, 1f, 1.25f) }
            .pointerInput(Unit) { detectTapGestures { finish() } }
            .clearAndSetSemantics { },
    ) {
        drawRect(background)
        val t = time.value
        val burst = maxOf(burst(t, 0.08f, 0.2f), burst(t, 0.62f, 0.16f))
        val step = floor(t * 20f)
        val split = burst * (4f + 5f * noise(step)).dp.toPx()
        if (burst > 0f) {
            drawMark(t, -split, Cyan, measurer, wordSize)
            drawMark(t, split, Pink, measurer, wordSize)
        }
        drawMark(t, 0f, null, measurer, wordSize)
        val line = 1.dp.toPx()
        var y = 0f
        while (y < size.height) {
            drawRect(background.copy(alpha = 0.22f), Offset(0f, y), Size(size.width, line))
            y += line * 3f
        }
    }
}

/** Draws the emblem and name; [tint] replaces every colour for the glitch copies. */
private fun DrawScope.drawMark(
    t: Float,
    dx: Float,
    tint: Color?,
    measurer: TextMeasurer,
    wordSize: androidx.compose.ui.unit.TextUnit,
) {
    val blend = if (tint == null) BlendMode.SrcOver else BlendMode.Screen
    val unit = 2.dp.toPx() // the emblem is drawn on a 100 x 100 grid, so it is 200 dp wide
    val rise = easeOut(progress(t, 0.1f, 0.45f)) * 34.dp.toPx()
    val c = Offset(size.width / 2f + dx, size.height / 2f - rise)
    val red = tint ?: Red
    val orbit = Size(72f * unit, 26f * unit)
    repeat(5) { i ->
        rotate(i * 72f, c) {
            val corner = Offset(c.x - 36f * unit, c.y - 13f * unit)
            if (tint == null) drawOval(red.copy(alpha = 0.16f), corner, orbit, style = Stroke(9f * unit))
            drawOval(red, corner, orbit, style = Stroke(2.5f * unit), blendMode = blend)
            val angle = (t * 5f + i).toDouble() % (2 * PI)
            val electron = Offset(
                c.x + 36f * unit * cos(angle).toFloat(),
                c.y + 13f * unit * sin(angle).toFloat(),
            )
            drawCircle(red, 2.9f * unit, electron, blendMode = blend)
        }
    }
    drawCircle(red, 11f * unit, c, style = Stroke(2.5f * unit), blendMode = blend)
    drawCircle(red, 4f * unit, c, blendMode = blend)

    val style = TextStyle(fontFamily = MonoFamily, fontWeight = FontWeight.Bold, fontSize = wordSize)
    val cell = measurer.measure("N", style).size.width.toFloat()
    val top = c.y + 86.dp.toPx()
    val left = c.x - cell * LETTERS.length
    LETTERS.forEachIndexed { i, letter ->
        val start = 0.22f + i * 0.07f
        if (t < start) return@forEachIndexed
        val locked = t >= start + 0.22f
        val glyph = if (locked) letter else SCRAMBLE[(floor(t * 16f).toInt() * 5 + i * 3) % SCRAMBLE.length]
        val color = tint ?: if (locked) Color.White else if (i % 2 == 0) Cyan else Pink
        val x = left + cell * 2 * i
        drawText(measurer.measure(glyph.toString(), style), color, Offset(x, top), blendMode = blend)
        if (locked) drawText(measurer.measure(".", style), red, Offset(x + cell, top), blendMode = blend)
    }
}

private fun progress(t: Float, from: Float, to: Float): Float = ((t - from) / (to - from)).coerceIn(0f, 1f)

private fun easeOut(x: Float): Float = 1f - (1f - x) * (1f - x) * (1f - x)

private fun burst(t: Float, start: Float, length: Float): Float =
    if (t >= start && t < start + length) 1f - (t - start) / length * 0.6f else 0f

private fun noise(seed: Float): Float = (sin(seed * 127.1f) * 43758.547f).let { it - floor(it) }
