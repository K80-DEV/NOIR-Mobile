package com.newoether.agora.ui.fold

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate

/**
 * How much a face is disturbed at [time], from 0 to 1. It comes in short bursts with rest in between,
 * and never more often than twice in three seconds, so that it does not flicker.
 */
internal fun glitchAt(time: Float, strength: Float): Float = if (strength < 0.05f) 0f else when ((time * STEPS).toInt() % (STEPS / 2)) {
    in 2..5 -> strength
    in 20..21 -> strength * 0.6f
    else -> 0f
}

/** Strips of the face jump aside, with a red and a blue shadow, like a picture with a bad connection. */
internal fun Modifier.glitch(time: () -> Float, strength: () -> Float): Modifier = drawWithContent {
    val much = glitchAt(time(), strength())
    if (much == 0f) {
        drawContent()
        return@drawWithContent
    }
    val step = (time() * STEPS).toInt()
    /** From -1 to 1, another number for every step and [i]. */
    fun chance(i: Int): Float = (((step * 7919 + i * 104_729) * 1_103_515_245 + 12_345 ushr 8) and 0xFFFF) / 32_768f - 1f
    val far = size.width * 0.045f * much
    drawContent()
    for ((color, side) in listOf(Color(0xFFFF2A4D) to -1f, Color(0xFF19E3FF) to 1f)) drawIntoCanvas { canvas ->
        val ghost = Paint().apply {
            alpha = 0.45f * much
            blendMode = BlendMode.Screen
            colorFilter = ColorFilter.tint(color, BlendMode.Modulate)
        }
        canvas.saveLayer(Rect(-far, 0f, size.width + far, size.height), ghost)
        translate(left = side * far * (0.5f + 0.3f * chance(1))) { this@drawWithContent.drawContent() }
        canvas.restore()
    }
    repeat(STRIPS) { i ->
        val high = size.height * (0.03f + 0.04f * (chance(10 + i) + 1f))
        val top = (size.height - high) * (chance(20 + i) + 1f) / 2f
        val aside = far * 1.6f * chance(30 + i)
        clipRect(top = top, bottom = top + high, left = -far * 2, right = size.width + far * 2) {
            translate(left = aside) { this@drawWithContent.drawContent() }
            drawRect(Color(0xFF19E3FF).copy(alpha = 0.10f * much), androidx.compose.ui.geometry.Offset(0f, top), Size(size.width, high))
        }
    }
}

/** Twelve changes in a second. */
private const val STEPS = FACE_LOOP_MILLIS * 12 / 1000
private const val STRIPS = 4
