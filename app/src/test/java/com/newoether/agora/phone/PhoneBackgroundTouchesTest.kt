package com.newoether.agora.phone

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.view.MotionEvent
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhoneBackgroundTouchesTest {
    private val sent = mutableListOf<Triple<Int, Float, Float>>()
    private val touches = PhoneBackgroundTouches(720, 1600) { action, x, y, _ -> sent += Triple(action, x, y) }
        .also { it.viewport = IntSize(1000, 800) }

    private fun finger(action: Int, x: Float, y: Float) = MotionEvent.obtain(0, 0, action, x, y, 0).let { touches.handle(it); it.recycle() }

    @Test fun aFingerReachesThePlaceItPointsAt() {
        // The screen is 360 x 800 in the middle of the view, at half its size.
        finger(MotionEvent.ACTION_DOWN, 320f, 0f)
        finger(MotionEvent.ACTION_MOVE, 500f, 400f)
        finger(MotionEvent.ACTION_UP, 5000f, 400f)
        assertEquals(listOf(Triple(MotionEvent.ACTION_DOWN, 0f, 0f), Triple(MotionEvent.ACTION_MOVE, 360f, 800f), Triple(MotionEvent.ACTION_UP, 360f, 800f)), sent)
    }

    @Test fun aFingerBesideTheScreenDoesNothing() {
        finger(MotionEvent.ACTION_DOWN, 100f, 400f)
        finger(MotionEvent.ACTION_MOVE, 500f, 400f)
        finger(MotionEvent.ACTION_UP, 500f, 400f)
        assertTrue(sent.isEmpty())
    }

    @Test fun aPanelThatClosesTakesTheFingerAway() {
        touches.cancel(0)
        finger(MotionEvent.ACTION_DOWN, 500f, 400f)
        touches.cancel(0)
        finger(MotionEvent.ACTION_UP, 500f, 400f)
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL), sent.map { it.first })
    }

    @Test fun theCardHasAButtonInItsCornerAndGripsBelow() {
        fun hit(x: Float, y: Float) = previewCardHit(x, y, 264f, 586f, reach = 40f, bar = 44f, density = 2f)
        assertEquals(PreviewGesture.DOCK, hit(250f, 20f))
        assertEquals(PreviewGesture.CARD, hit(100f, 200f))
        assertEquals(PreviewGesture.HANDLE, hit(130f, -20f))
        assertEquals(PreviewGesture.BOTTOM_START, hit(5f, 580f))
        assertEquals(PreviewGesture.BOTTOM_END, hit(260f, 580f))
        assertEquals(PreviewGesture.BOTTOM_CENTER, hit(132f, 580f))
        assertEquals(PreviewGesture.NONE, hit(400f, 20f))
    }

    @Test fun onlyAScreenWithoutAnythingOnItIsBlank() {
        val picture = Bitmap.createBitmap(720, 1600, Bitmap.Config.ARGB_8888)
        picture.eraseColor(Color.BLACK)
        assertTrue(isBlankScreen(picture))
        // NOIR's own border.
        for (y in 0 until 1600) { picture.setPixel(0, y, Color.CYAN); picture.setPixel(719, y, Color.CYAN) }
        assertTrue(isBlankScreen(picture))
        picture.eraseColor(Color.rgb(20, 18, 24))
        assertFalse(isBlankScreen(picture))
    }
}
