package com.newoether.agora.phone

import android.graphics.Bitmap
import android.graphics.Rect

/** Device effects are isolated from lease/admission decisions for no-effect refusal tests. */
internal interface PhoneDevice {
    suspend fun foreground(): String
    suspend fun screenshot(): Bitmap
    suspend fun nodes(): List<PhoneNode>
    /** Like [nodes], as fast as the device can and with what covers them. */
    suspend fun view(): PhoneView = PhoneView(nodes())
    suspend fun tap(x: Int, y: Int, durationMs: Long)
    suspend fun swipe(x: Int, y: Int, endX: Int, endY: Int, durationMs: Long)
    suspend fun type(text: String)
    suspend fun key(key: String)
    suspend fun launch(packageName: String)
    suspend fun apps(): List<PhoneApp>
    fun dimensions(): Triple<Int, Int, Int>
}

internal data class PhoneNode(
    val index: Int,
    val bounds: Rect,
    val text: String,
    val role: String,
    val enabled: Boolean,
    val selected: Boolean,
    val editable: Boolean,
    val password: Boolean,
    /** Index of the nearest listed node around this one, or -1. */
    val parent: Int = -1,
    val clickable: Boolean = false,
    val longClickable: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val focused: Boolean = false,
    /** Where it scrolls: "down", "up", "down, up", or "" if it does not. */
    val scroll: String = "",
    val id: String = "",
    /** Its description where that differs from [text]. */
    val description: String = "",
    val hint: String = "",
)

internal data class PhoneApp(val packageName: String, val label: String)
internal open class PhoneFailure(val code: String, detail: String = code) : Exception(detail)

/** A list of steps that ended early. [extra] tells the model how far it got and what is on the screen. */
internal class PhoneStepFailure(cause: PhoneFailure, detail: String, val extra: Map<String, kotlinx.serialization.json.JsonElement>) :
    PhoneFailure(cause.code, detail)
