package com.newoether.agora.update

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

internal enum class UpdateMethod { SYSTEM, SHIZUKU, ROOT, BROWSER }

/** How this phone installs new versions. Not part of backups: another phone may have other ways. */
internal data class UpdateSettings(
    val method: UpdateMethod = UpdateMethod.SYSTEM,
    val automatic: Boolean = false,
    /** Days a version must have been out before it is installed automatically. */
    val waitDays: Int = 3,
    /** Installs the latest security update at once, also while [automatic] is off. Hard to turn off on purpose. */
    val security: Boolean = true,
    val keepBackups: Int = 3,
    /** Version that was tried last, and when. Only a security update is tried again automatically, once a day. */
    val tried: String = "",
    val triedAt: Long = 0,
    /** Version for which the last backup was made, and when. */
    val backupFor: String = "",
    val backupAt: Long = 0,
) {
    /** Whether NOIR has to look for versions by itself. */
    val watches: Boolean get() = security || (automatic && method != UpdateMethod.BROWSER)
}

internal class UpdatePreferences(private val store: DataStore<Preferences>, scope: CoroutineScope) {
    val saved: Flow<UpdateSettings> = store.data.map { read(it) }
    val settings: StateFlow<UpdateSettings> = saved.stateIn(scope, SharingStarted.Eagerly, UpdateSettings())

    suspend fun current(): UpdateSettings = saved.first()

    suspend fun change(change: (UpdateSettings) -> UpdateSettings) {
        store.edit {
            val next = change(read(it))
            it[METHOD] = next.method.name
            it[AUTOMATIC] = next.automatic
            it[WAIT] = next.waitDays
            it[SECURITY] = next.security
            it[KEEP] = next.keepBackups
            it[TRIED] = next.tried
            it[TRIED_AT] = next.triedAt
            it[BACKUP_FOR] = next.backupFor
            it[BACKUP_AT] = next.backupAt
        }
    }

    private fun read(from: Preferences): UpdateSettings {
        val default = UpdateSettings()
        return UpdateSettings(
            method = UpdateMethod.entries.firstOrNull { it.name == from[METHOD] } ?: default.method,
            automatic = from[AUTOMATIC] ?: default.automatic,
            waitDays = (from[WAIT] ?: default.waitDays).coerceIn(0, 365),
            security = from[SECURITY] ?: default.security,
            keepBackups = (from[KEEP] ?: default.keepBackups).coerceIn(1, 100),
            tried = from[TRIED].orEmpty(),
            triedAt = from[TRIED_AT] ?: 0,
            backupFor = from[BACKUP_FOR].orEmpty(),
            backupAt = from[BACKUP_AT] ?: 0,
        )
    }

    private companion object {
        val METHOD = stringPreferencesKey("update_method")
        val AUTOMATIC = booleanPreferencesKey("update_automatic")
        val WAIT = intPreferencesKey("update_wait_days")
        val SECURITY = booleanPreferencesKey("update_security")
        val KEEP = intPreferencesKey("update_keep_backups")
        val TRIED = stringPreferencesKey("update_tried")
        val TRIED_AT = longPreferencesKey("update_tried_at")
        val BACKUP_FOR = stringPreferencesKey("update_backup_for")
        val BACKUP_AT = longPreferencesKey("update_backup_at")
    }
}
