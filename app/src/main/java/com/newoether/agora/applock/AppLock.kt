package com.newoether.agora.applock

import android.app.KeyguardManager
import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class AppLockSettings(
    val enabled: Boolean = false,
    /** How long NOIR stays open after it was left. */
    val minutes: Int = 1,
    /** Whether the assistant's panel opens without asking. */
    val assistantFree: Boolean = false,
)

/**
 * Whether NOIR has to ask for the phone's fingerprint, face or PIN before it shows anything.
 *
 * It keeps people out who hold the phone while it is unlocked. It does not encrypt anything, and tasks go on.
 * The settings are in a file of their own: they are read before the first screen, and never leave the phone
 * with an export.
 */
internal class AppLock(private val stored: SharedPreferences, private val now: () -> Long = SystemClock::elapsedRealtime) {
    private val _settings = MutableStateFlow(
        AppLockSettings(
            stored.getBoolean("enabled", false),
            stored.getInt("minutes", 1),
            stored.getBoolean("assistant_free", false),
        ),
    )
    val settings: StateFlow<AppLockSettings> = _settings.asStateFlow()

    private var open = false
    private var visible = 0
    private var leftAt = 0L

    /** Whether something of NOIR may only be shown after unlocking. */
    @get:Synchronized
    val locked: Boolean
        get() {
            if (!_settings.value.enabled) return false
            // Turning the phone and coming back from the unlock screen also stop a screen for a moment.
            val allowed = maxOf(_settings.value.minutes * 60_000L, MOMENT_MS)
            if (open && visible == 0 && now() - leftAt >= allowed) open = false
            return !open
        }

    /** A screen of NOIR comes to the front. True if it has to stay covered. */
    @Synchronized
    fun shown(): Boolean = locked.also { visible++ }

    @Synchronized
    fun hidden() {
        visible = maxOf(0, visible - 1)
        if (visible == 0) leftAt = now()
    }

    /** Locks right away, however long NOIR may stay open otherwise. */
    @Synchronized
    fun close() {
        open = false
    }

    @Synchronized
    fun unlock() {
        open = true
        leftAt = now()
    }

    fun change(settings: AppLockSettings) {
        stored.edit(commit = true) {
            putBoolean("enabled", settings.enabled)
            putInt("minutes", settings.minutes)
            putBoolean("assistant_free", settings.assistantFree)
        }
        _settings.value = settings
    }

    companion object {
        private const val MOMENT_MS = 3_000L
        val MINUTES = listOf(0, 1, 5, 15)

        @Volatile
        private var instance: AppLock? = null

        fun get(context: Context): AppLock = instance ?: synchronized(this) {
            instance ?: AppLock(context.applicationContext.getSharedPreferences("app_lock", Context.MODE_PRIVATE)).also { instance = it }
        }

        /** Whether the phone itself has a PIN, a pattern or a password. Without one there is nothing to ask for. */
        fun available(context: Context): Boolean = context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true
    }
}
