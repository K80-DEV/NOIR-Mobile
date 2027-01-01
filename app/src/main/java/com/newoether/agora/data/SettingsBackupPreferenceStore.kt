package com.newoether.agora.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.newoether.agora.util.SecretCrypto
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

internal data class BackupSettingsSnapshot(
    val enabled: Boolean,
    val periodHours: Int,
    val categories: String,
    val directory: String,
    val deleteEnabled: Boolean,
    val deletePeriodHours: Int,
    val lastBackup: Long,
    /** As stored: encrypted by the phone. Empty means backups are not encrypted. */
    val storedPassword: String = "",
) {
    /** Null if backups are not encrypted. Fails rather than let an unencrypted one be made by mistake. */
    fun password(): String? = storedPassword.ifEmpty { null }?.let { stored ->
        SecretCrypto.decrypt(stored).ifEmpty { throw java.io.IOException("Set the password for automatic backups again") }
    }

    fun due(now: Long) = enabled && now - lastBackup >= periodHours * 3600_000L
}

/** Why no backup could be made. Kept by name. */
enum class BackupTrouble { FOLDER, NOTHING, SPACE, PASSWORD, OTHER }

/** [failingSince] is 0 while all is well. */
data class BackupStatus(val lastBackup: Long = 0, val failingSince: Long = 0, val trouble: BackupTrouble? = null)

/**
 * Owns the scheduled-backup and retention preferences: whether the periodic backup runs, how often,
 * what it covers, where it writes, and when it last succeeded. The worker and the Data Control page
 * read the same store, so the schedule has a single owner instead of being spread across the
 * settings facade.
 */
internal class SettingsBackupPreferenceStore(private val dataStore: DataStore<Preferences>) {
    val autoBackupEnabled: Flow<Boolean> = dataStore.data.map { it[AUTO_BACKUP_ENABLED] ?: true }
    val autoBackupPeriodHours: Flow<Int> = dataStore.data.map { it[AUTO_BACKUP_PERIOD_HOURS] ?: DEFAULT_PERIOD_HOURS }
    val autoBackupCategories: Flow<String> = dataStore.data.map { it[AUTO_BACKUP_CATEGORIES] ?: DEFAULT_CATEGORIES }
    val autoBackupDirectory: Flow<String> = dataStore.data.map { it[AUTO_BACKUP_DIRECTORY] ?: DEFAULT_DIRECTORY }
    val autoDeleteEnabled: Flow<Boolean> = dataStore.data.map { it[AUTO_DELETE_ENABLED] ?: true }
    val autoDeletePeriodHours: Flow<Int> = dataStore.data.map { it[AUTO_DELETE_PERIOD_HOURS] ?: DEFAULT_DELETE_PERIOD_HOURS }
    val autoBackupEncrypted: Flow<Boolean> = dataStore.data.map { !it[AUTO_BACKUP_PASSWORD].isNullOrEmpty() }
    val lastBackupTimestamp: Flow<Long> = dataStore.data.map { it[LAST_BACKUP_TIMESTAMP] ?: 0L }

    val status: Flow<BackupStatus> = dataStore.data.map { prefs ->
        val since = prefs[FAILING_SINCE] ?: 0L
        BackupStatus(
            prefs[LAST_BACKUP_TIMESTAMP] ?: 0L, since,
            if (since == 0L) null else BackupTrouble.entries.firstOrNull { it.name == prefs[FAILING_WHY] } ?: BackupTrouble.OTHER,
        )
    }

    /** True if the user has to hear of it: at first, when the reason changes, and every three days. Every hour would be a nuisance. */
    suspend fun saveFailure(trouble: BackupTrouble, now: Long): Boolean {
        var tell = false
        dataStore.edit {
            val told = it[FAILING_TOLD] ?: 0L
            tell = it[FAILING_SINCE] == null || it[FAILING_WHY] != trouble.name || now - told !in 0 until TELL_AGAIN_MS
            if (it[FAILING_SINCE] == null) it[FAILING_SINCE] = now
            it[FAILING_WHY] = trouble.name
            if (tell) it[FAILING_TOLD] = now
        }
        return tell
    }

    suspend fun snapshot(): BackupSettingsSnapshot = dataStore.data.first().let { prefs ->
        BackupSettingsSnapshot(
            enabled = prefs[AUTO_BACKUP_ENABLED] ?: true,
            periodHours = prefs[AUTO_BACKUP_PERIOD_HOURS] ?: DEFAULT_PERIOD_HOURS,
            categories = prefs[AUTO_BACKUP_CATEGORIES] ?: DEFAULT_CATEGORIES,
            directory = prefs[AUTO_BACKUP_DIRECTORY] ?: DEFAULT_DIRECTORY,
            deleteEnabled = prefs[AUTO_DELETE_ENABLED] ?: true,
            deletePeriodHours = prefs[AUTO_DELETE_PERIOD_HOURS] ?: DEFAULT_DELETE_PERIOD_HOURS,
            lastBackup = prefs[LAST_BACKUP_TIMESTAMP] ?: 0L,
            storedPassword = prefs[AUTO_BACKUP_PASSWORD].orEmpty(),
        )
    }

    suspend fun saveAutoBackupEnabled(enabled: Boolean) {
        dataStore.edit { it[AUTO_BACKUP_ENABLED] = enabled }
    }

    suspend fun saveAutoBackupPeriodHours(hours: Int) {
        dataStore.edit { it[AUTO_BACKUP_PERIOD_HOURS] = hours }
    }

    suspend fun saveAutoBackupCategories(categories: String) {
        dataStore.edit { it[AUTO_BACKUP_CATEGORIES] = categories }
    }

    suspend fun saveAutoBackupDirectory(path: String) {
        dataStore.edit { it[AUTO_BACKUP_DIRECTORY] = path }
    }

    suspend fun saveAutoDeleteEnabled(enabled: Boolean) {
        dataStore.edit { it[AUTO_DELETE_ENABLED] = enabled }
    }

    suspend fun saveAutoDeletePeriodHours(hours: Int) {
        dataStore.edit { it[AUTO_DELETE_PERIOD_HOURS] = hours }
    }

    /**
     * False if the phone could not protect the password: then nothing changes. With a new password the next backup is due
     * at once, because the ones made before it cannot be sent to Nextcloud.
     */
    suspend fun saveAutoBackupPassword(password: String?): Boolean {
        val stored = password?.let(SecretCrypto::encrypt).orEmpty()
        if (password != null && !SecretCrypto.isEncrypted(stored)) return false
        dataStore.edit {
            if (password == null) it.remove(AUTO_BACKUP_PASSWORD) else {
                it[AUTO_BACKUP_PASSWORD] = stored
                it.remove(LAST_BACKUP_TIMESTAMP)
            }
        }
        return true
    }

    suspend fun saveLastBackupTimestamp(timestamp: Long) {
        dataStore.edit {
            it[LAST_BACKUP_TIMESTAMP] = timestamp
            it.remove(FAILING_SINCE); it.remove(FAILING_WHY); it.remove(FAILING_TOLD)
        }
    }

    companion object {
        const val TELL_AGAIN_MS = 3 * 24 * 3600_000L
        const val DEFAULT_PERIOD_HOURS = 24
        const val DEFAULT_DELETE_PERIOD_HOURS = 168
        const val DEFAULT_CATEGORIES = "conversations,memories,system_prompts,settings"
        const val DEFAULT_DIRECTORY = "Download/NOIR/Backup"
    }
}
