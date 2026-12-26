package com.newoether.agora.phone

import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import kotlin.math.min

/** Where an image of [width] x [height] lies in [viewport]: as large as it fits, in the middle. */
internal fun fitInside(viewport: Size, width: Int, height: Int): Rect {
    if (viewport.width <= 0f || viewport.height <= 0f) return Rect.Zero
    val scale = min(viewport.width / width, viewport.height / height)
    val size = Size(width * scale, height * scale)
    return Rect(Offset((viewport.width - size.width) / 2, (viewport.height - size.height) / 2), size)
}

/** Forwards one finger on a view of the background screen to that screen, wherever the view shows it. */
internal class PhoneBackgroundTouches(
    private val width: Int,
    private val height: Int,
    private val send: (action: Int, x: Float, y: Float, downTime: Long) -> Unit,
) {
    var viewport = IntSize.Zero
    private var injected: Offset? = null

    /**
     * Viewport point to display pixels. A gesture starts only on the image; once started, a finger
     * past the image edge sticks to the edge.
     */
    private fun toDisplay(x: Float, y: Float, starting: Boolean): Offset? {
        val shown = fitInside(Size(viewport.width.toFloat(), viewport.height.toFloat()), width, height)
        if (shown.width <= 0f) return null
        val rawX = (x - shown.left) * width / shown.width
        val rawY = (y - shown.top) * height / shown.height
        if (starting && (rawX < 0f || rawY < 0f || rawX >= width || rawY >= height)) return null
        return Offset(rawX.coerceIn(0f, (width - 1).toFloat()), rawY.coerceIn(0f, (height - 1).toFloat()))
    }

    fun handle(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> toDisplay(event.x, event.y, starting = true)?.let { point ->
                injected = point
                send(MotionEvent.ACTION_DOWN, point.x, point.y, event.downTime)
            }
            // A move without an injected down would reach the display as a stray gesture.
            MotionEvent.ACTION_MOVE -> if (injected != null) {
                toDisplay(event.x, event.y, starting = false)?.let { point ->
                    injected = point
                    send(MotionEvent.ACTION_MOVE, point.x, point.y, event.downTime)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                injected?.let { point -> send(event.actionMasked, point.x, point.y, event.downTime) }
                injected = null
            }
        }
    }

    /** Ends a forwarded gesture without a tap, so the display never keeps a finger down. */
    fun cancel(downTime: Long) {
        injected?.let { point -> send(MotionEvent.ACTION_CANCEL, point.x, point.y, downTime) }
        injected = null
    }
}
