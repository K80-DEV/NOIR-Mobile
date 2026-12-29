package com.newoether.agora.data.cloud

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import androidx.core.content.edit
import com.newoether.agora.data.BACKUP_SUFFIX
import com.newoether.agora.data.BackupEntry
import com.newoether.agora.data.NOIR_BACKUP_PREFIX
import com.newoether.agora.service.WorkInProgress
import com.newoether.agora.sync.noir.NoirAccount
import com.newoether.agora.sync.noir.NoirHttpException
import com.newoether.agora.sync.noir.NoirStoredBackup
import com.newoether.agora.util.DebugLog
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class ServerProblem { LOGIN, OLD_SERVER, OFF, SPACE, PHONE_SPACE, UNREACHABLE, NOT_ENCRYPTED, NOT_MADE, OTHER }

internal data class ServerBackupState(
    /** The automatic backups go there. */
    val on: Boolean = false,
    val keep: Int = 7,
    val wifiOnly: Boolean = true,
    val lastName: String = "",
    val lastAt: Long = 0,
    val problem: ServerProblem? = null,
    /** Percent of what is on its way to the server, or from it. */
    val sending: Int? = null,
    val fetching: Int? = null,
    /** A backup by hand is being made. */
    val making: Boolean = false,
    /** What is there, of all phones of this account. Null until it was asked. */
    val items: List<NoirStoredBackup>? = null,
    val used: Long = 0,
    val limit: Long = 0,
) {
    val busy get() = making || sending != null || fetching != null
}

/**
 * Keeps backups on the user's NOIR server, over the connection that syncs. Only encrypted ones, and the server never gets
 * the password. Like [CloudBackup], this has a file of its own and is in no export.
 */
internal class ServerBackup(
    private val stored: SharedPreferences,
    private val scope: CoroutineScope,
    private val account: suspend () -> NoirAccount?,
    /** Tells the connection when the server ended the sign-in. */
    private val failed: (NoirAccount, Exception) -> Unit,
    private val newest: suspend () -> BackupEntry?,
    private val open: (BackupEntry) -> InputStream,
    private val schedule: (wifiOnly: Boolean) -> Unit,
    /** Where a backup waits while it is imported. */
    private val folder: File,
    private val piece: Int = 4 * 1024 * 1024,
    private val pauseMs: Long = 2_000,
) {
    private val _state = MutableStateFlow(
        ServerBackupState(
            on = stored.getBoolean("on", false), keep = stored.getInt("keep", 7), wifiOnly = stored.getBoolean("wifi_only", true),
            lastName = stored.getString("last_name", null).orEmpty(), lastAt = stored.getLong("last_at", 0),
        ),
    )
    val state: StateFlow<ServerBackupState> = _state.asStateFlow()
    private val transfer = Mutex()
    private var job: Job? = null

    /** For the account that is signed in now. With another one, nothing is sent until the user turns it on there. */
    fun turn(on: Boolean) {
        scope.launch {
            val id = account()?.id
            if (on && id == null) return@launch _state.update { it.copy(problem = ServerProblem.LOGIN) }
            stored.edit(commit = true) {
                putBoolean("on", on)
                if (on) putString("account", id).remove("last_name").remove("last_at")
            }
            _state.update { if (on) it.copy(on = true, problem = null, lastName = "", lastAt = 0) else it.copy(on = false, problem = null) }
            backupMade()
        }
    }

    fun change(keep: Int = _state.value.keep, wifiOnly: Boolean = _state.value.wifiOnly) {
        stored.edit { putInt("keep", keep).putBoolean("wifi_only", wifiOnly) }
        _state.update { it.copy(keep = keep, wifiOnly = wifiOnly) }
        backupMade()
    }

    /** There may be something to send. */
    fun backupMade() {
        if (_state.value.on) schedule(_state.value.wifiOnly)
    }

    /** Null if the newest backup is on the server now, or if there is nothing to do. [renew] makes one that is encrypted. */
    suspend fun sendEncrypted(encrypts: suspend () -> Boolean, renew: suspend () -> Boolean): ServerProblem? {
        if (!_state.value.on) return null
        val problem = sendNewest()
        return if (problem == ServerProblem.NOT_ENCRYPTED && encrypts() && renew()) sendNewest() else problem
    }

    /** By hand, whatever the schedule and the kind of network. */
    fun backUpNow(make: suspend () -> Boolean) = run {
        _state.update { it.copy(making = true) }
        val made = try {
            make()
        } finally {
            _state.update { it.copy(making = false) }
        }
        if (made) sendNewest(byHand = true) else _state.update { it.copy(problem = ServerProblem.NOT_MADE) }
        if (_state.value.problem == null) look()
    }

    fun refresh() = run { look() }

    fun delete(item: NoirStoredBackup) = run {
        attempt { show(it.api.deleteBackup(item.folder, item.name)) }
    }

    /** Fetches [item] and hands it over for the import. It goes on where an earlier attempt broke off. */
    fun fetch(item: NoirStoredBackup, ready: (Uri) -> Unit) = run {
        val file = attempt { account -> WorkInProgress.during { transfer.withLock { download(account, item) } } }
        _state.update { it.copy(fetching = null) }
        if (file != null) ready(Uri.fromFile(file))
    }

    fun cancel() {
        job?.cancel()
    }

    private fun run(block: suspend () -> Unit) {
        if (job?.isActive == true) return
        job = scope.launch {
            try {
                block()
            } finally {
                _state.update { it.copy(making = false, sending = null, fetching = null) }
            }
        }
    }

    private suspend fun look() {
        val before = _state.value.problem
        attempt { show(it.api.backups()) }
        // That the server answers does not mean that the last backup got there.
        if (_state.value.problem == null && before in setOf(ServerProblem.SPACE, ServerProblem.NOT_ENCRYPTED, ServerProblem.NOT_MADE)) {
            _state.update { it.copy(problem = before) }
        }
    }

    private fun show(found: com.newoether.agora.sync.noir.NoirStoredBackups) =
        _state.update { it.copy(items = found.items, used = found.used, limit = found.limit) }

    /** Null if it failed. The state then says why. */
    private suspend fun <T> attempt(block: suspend (NoirAccount) -> T): T? {
        var signedIn: NoirAccount? = null
        return try {
            signedIn = account() ?: throw ServerException(ServerProblem.LOGIN)
            block(signedIn).also { _state.update { it.copy(problem = null) } }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            DebugLog.w("ServerBackup", "It failed: ${failure.message}")
            val problem = problemOf(failure)
            _state.update { it.copy(problem = problem) }
            signedIn?.let { failed(it, failure) }
            null
        }
    }

    private suspend fun sendNewest(byHand: Boolean = false): ServerProblem? = transfer.withLock {
        attempt { account ->
            if (!byHand && account.id != stored.getString("account", null)) throw ServerException(ServerProblem.LOGIN)
            val backup = newest()
            if (backup != null && (byHand || backup.name != _state.value.lastName)) WorkInProgress.during { send(account, backup) }
        }
        _state.update { it.copy(sending = null) }
        _state.value.problem
    }

    private suspend fun send(account: NoirAccount, backup: BackupEntry) = withContext(Dispatchers.IO) {
        // One from before version 0.8.7.9 has another name. The next one is right.
        if (!backup.name.startsWith(NOIR_BACKUP_PREFIX) || !backup.name.endsWith(BACKUP_SUFFIX)) throw ServerException(ServerProblem.NOT_ENCRYPTED)
        val size = encryptedSize { open(backup) } ?: throw ServerException(ServerProblem.NOT_ENCRYPTED)
        val place = place()
        val keep = _state.value.keep
        _state.update { it.copy(sending = 0) }
        var there = patiently { account.api.backupPiece(place, backup.name, size, 0, keep, ByteArray(0)) }
        if (!there.done) open(backup).use { source ->
            var at = 0L
            val buffer = ByteArray(piece)
            while (!there.done) {
                // The source only goes forward. If the server has less than before, the next run begins again.
                if (there.have < at) throw IOException("The server lost a part")
                source.skipExactly(there.have - at)
                at = there.have
                val length = source.fill(buffer)
                if (length == 0) throw EOFException("The backup changed while it was sent")
                val from = at
                there = patiently { account.api.backupPiece(place, backup.name, size, from, keep, buffer.copyOf(length)) }
                if (there.have <= from) throw IOException("The server does not take the backup")
                at += length
                _state.update { it.copy(sending = (at * 100 / size).toInt()) }
            }
        }
        val now = System.currentTimeMillis()
        stored.edit { putString("last_name", backup.name).putLong("last_at", now) }
        _state.update { it.copy(lastName = backup.name, lastAt = now) }
    }

    private suspend fun download(account: NoirAccount, item: NoirStoredBackup): File = withContext(Dispatchers.IO) {
        val file = File(folder, item.name)
        val part = File(folder, item.name + ".part")
        folder.mkdirs()
        folder.listFiles().orEmpty().filter { it != part }.forEach(File::delete)
        if (part.length() > item.size) part.delete()
        if (folder.usableSpace < item.size - part.length() + SPARE) throw ServerException(ServerProblem.PHONE_SPACE)
        patiently {
            account.api.fetchBackup(item.folder, item.name, part) { have -> _state.update { it.copy(fetching = (have * 100 / item.size.coerceAtLeast(1)).toInt()) } }
        }
        // Whoever has the server could hand out something else. An encrypted backup proves with the password that it is real.
        if (encryptedSize { part.inputStream() } != item.size || !part.renameTo(file)) {
            part.delete()
            throw IOException("The backup did not arrive as a whole")
        }
        file
    }

    /** A short break of the connection is no reason to begin again. */
    private suspend fun <T> patiently(block: suspend () -> T): T {
        repeat(2) {
            try {
                return block()
            } catch (failure: IOException) {
                if (failure is NoirHttpException) throw failure
                delay(pauseMs * (it + 1))
            }
        }
        return block()
    }

    /** Every phone has its own folder, so that they do not delete each other's backups. */
    private fun place(): String = stored.getString("folder", null)
        ?: CloudBackup.folderName(Build.MODEL, SecureRandom().nextInt(0x10000)).trim(' ', '-').also { stored.edit(commit = true) { putString("folder", it) } }

    private class ServerException(val problem: ServerProblem) : IOException(problem.name)

    companion object {
        private const val SPARE = 64L * 1024 * 1024

        fun preferences(context: Context): SharedPreferences = context.getSharedPreferences("server_backup", Context.MODE_PRIVATE)

        fun folder(context: Context) = File(context.cacheDir, "server_backup")

        private fun problemOf(failure: Exception): ServerProblem = when {
            failure is ServerException -> failure.problem
            failure is NoirHttpException -> when (failure.status) {
                401, 426 -> ServerProblem.LOGIN
                403 -> ServerProblem.OFF
                404 -> ServerProblem.OLD_SERVER
                422 -> ServerProblem.NOT_ENCRYPTED
                507 -> ServerProblem.SPACE
                502, 503, 504, 524 -> ServerProblem.UNREACHABLE
                else -> ServerProblem.OTHER
            }
            failure is IOException -> ServerProblem.UNREACHABLE
            else -> ServerProblem.OTHER
        }

        private fun InputStream.fill(buffer: ByteArray): Int {
            var have = 0
            while (have < buffer.size) {
                val read = read(buffer, have, buffer.size - have)
                if (read < 0) break
                have += read
            }
            return have
        }
    }
}
