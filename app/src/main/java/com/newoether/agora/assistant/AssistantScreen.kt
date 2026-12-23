package com.newoether.agora.assistant

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

private const val MAX_EDGE = 1568
private const val JPEG_QUALITY = 86

/** Words that point at what is on the screen right now. */
private val ABOUT_SCREEN = Regex(
    "\\b(screen|screenshot|this (page|article|post|video|picture|photo|image|chat|message|email|site|" +
        "website|app|thing)|on here|what('?s| is| am i| are we) (this|looking at)|looking at|read this|" +
        "summari[sz]e this|translate this|explain this)\\b|" +
        "\\b(bildschirm|pantalla|ecran|tela)\\b|écran|màn hình|экран|شاشة|الشاشة|画面|屏幕|螢幕|화면",
    RegexOption.IGNORE_CASE,
)

internal fun isAboutScreen(text: String): Boolean = ABOUT_SCREEN.containsMatchIn(text)

/** The picture of the screen from when the panel opened. It stays in memory until it is sent. */
internal class AssistantScreen {
    private var bitmap: Bitmap? = null
    private var jpeg: ByteArray? = null

    /** Whether the user chose to send it with the next question. */
    var attached = false

    val available: Boolean get() = bitmap != null

    fun set(picture: Bitmap?) {
        bitmap = picture
        jpeg = null
        if (picture == null) attached = false
    }

    /** The picture if [text] should carry it, once per choice. */
    fun takeFor(text: String, whenAsked: Boolean): ByteArray? {
        if (bitmap == null || !(attached || whenAsked && isAboutScreen(text))) return null
        attached = false
        return jpeg ?: bitmap?.let(::encode)?.also { jpeg = it }
    }

    private fun encode(picture: Bitmap): ByteArray {
        val readable = if (picture.config == Bitmap.Config.HARDWARE) {
            picture.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            picture
        }
        val scale = MAX_EDGE.toFloat() / max(readable.width, readable.height)
        val sized = if (scale >= 1f) readable else Bitmap.createScaledBitmap(
            readable,
            (readable.width * scale).roundToInt().coerceAtLeast(1),
            (readable.height * scale).roundToInt().coerceAtLeast(1),
            true,
        )
        return ByteArrayOutputStream().also { sized.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
            .toByteArray()
    }
}
