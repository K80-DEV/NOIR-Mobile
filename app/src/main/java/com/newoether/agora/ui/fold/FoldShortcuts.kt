package com.newoether.agora.ui.fold

import android.content.Context
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.KeyboardShortcutInfo
import androidx.annotation.StringRes
import androidx.compose.runtime.staticCompositionLocalOf
import com.newoether.agora.R

/** Works with Ctrl on a keyboard. [shift] has to be pressed as well, or not at all. */
internal enum class Shortcut(val keyCode: Int, @StringRes val label: Int, val shift: Boolean = false) {
    NEW_CHAT(KeyEvent.KEYCODE_N, R.string.new_chat),
    SECOND_CHAT(KeyEvent.KEYCODE_N, R.string.fold_second_open, shift = true),
    FIND(KeyEvent.KEYCODE_F, R.string.fold_key_find),
    SEARCH(KeyEvent.KEYCODE_K, R.string.fold_key_search),
    MODEL(KeyEvent.KEYCODE_M, R.string.fold_key_model),
    SEND(KeyEvent.KEYCODE_ENTER, R.string.fold_key_send),
    STOP(KeyEvent.KEYCODE_PERIOD, R.string.fold_stop),
    LIST(KeyEvent.KEYCODE_B, R.string.fold_key_list),
    CLOSE(KeyEvent.KEYCODE_W, R.string.fold_key_close),
    SETTINGS(KeyEvent.KEYCODE_COMMA, R.string.settings_title),
}

internal fun shortcutFor(keyCode: Int, ctrl: Boolean, shift: Boolean, alt: Boolean): Shortcut? =
    if (!ctrl || alt) null else Shortcut.entries.firstOrNull { it.keyCode == keyCode && it.shift == shift }

/** What one chat can do. It fills in what it offers at the moment, and takes it back when it is gone. */
internal class ChatActions {
    private val known = mutableMapOf<Shortcut, () -> Unit>()
    var focusInput: () -> Unit = {}
    var listShown: () -> Boolean = { false }
    var startVoice: () -> Unit = {}
    /** Told what the user just sent, so that the other chat can be asked the same. */
    var sent: (String) -> Unit = {}
    /** The text that is being written. The outer screen shows the same one. */
    var input: androidx.compose.foundation.text.input.TextFieldState? = null
    /** Sends a text as if it had been typed here. */
    var ask: (String) -> Unit = {}

    operator fun set(shortcut: Shortcut, action: () -> Unit) { known[shortcut] = action }
    /** Opens the field that searches all chats. The list has to be open. */
    var searchChats: () -> Unit = {}
    fun run(shortcut: Shortcut): Boolean = known[shortcut]?.let { it(); true } ?: false
}

/** Closes the chat it is read in. Null for the first one, which cannot be closed. */
internal val LocalCloseChat = staticCompositionLocalOf<(() -> Unit)?> { null }

internal val LocalChatActions = staticCompositionLocalOf<ChatActions?> { null }

/** Passes keys on to the chat that was used last. */
internal class ShortcutHub {
    var enabled = false
    val main = ChatActions()
    val second = ChatActions()
    var active = main
    /** Those that belong to the window and not to one of the chats. */
    val window = ChatActions()

    fun handle(event: KeyEvent): Boolean {
        if (!enabled) return false
        val shortcut = shortcutFor(event.keyCode, event.isCtrlPressed, event.isShiftPressed, event.isAltPressed) ?: return false
        // The release of a key that is ours must not reach a text field either.
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) return true
        return window.run(shortcut) || active.run(shortcut)
    }

    fun help(context: Context): KeyboardShortcutGroup? = if (!enabled) null else KeyboardShortcutGroup(
        context.getString(R.string.app_name),
        Shortcut.entries.map {
            KeyboardShortcutInfo(
                context.getString(it.label), it.keyCode,
                KeyEvent.META_CTRL_ON or if (it.shift) KeyEvent.META_SHIFT_ON else 0,
            )
        },
    )
}
