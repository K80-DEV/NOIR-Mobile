package com.newoether.agora.data.cloud

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.core.content.edit
import com.newoether.agora.data.BackupEntry
import com.newoether.agora.data.EncryptedArchive
import com.newoether.agora.data.isCompleteBackupName
import com.newoether.agora.sync.noir.NoirCertificate
import com.newoether.agora.sync.noir.NoirSyncApi
import com.newoether.agora.util.DebugLog
import com.newoether.agora.util.SecretCrypto
import java.io.IOException
import java.io.InputStream
import java.security.SecureRandom
import java.util.Base64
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

internal data class CloudState(
    /** Empty if no Nextcloud is connected. */
    val address: String = "",
    val login: String = "",
    val folder: String = "",
    val keep: Int = 7,
    val wifiOnly: Boolean = true,
    /** The newest backup that is there, and when it arrived. */
    val lastName: String = "",
    val lastAt: Long = 0,
    val problem: CloudProblem? = null,
    val problemStatus: Int = 0,
    /** The connection is being made. */
    val busy: Boolean = false,
    /** Android does not trust this certificate. The user decides. */
    val certificate: NoirCertificate? = null,
    /** The page where the user has to agree. */
    val page: String? = null,
    /** Percent of the backup that is on its way. */
    val sending: Int? = null,
) {
    val connected get() = address.isNotEmpty()
}

/**
 * Sends the newest automatic backup to the user's Nextcloud. Only encrypted ones: Nextcloud never gets
 * something that it could read. Like the app lock, this has a file of its own and is in no export.
 */
internal class CloudBackup(
    private val stored: SharedPreferences,
    private val scope: CoroutineScope,
    /** The newest complete automatic backup. */
    private val newest: suspend () -> BackupEntry?,
    private val open: (BackupEntry) -> InputStream,
    /** Asks for [sendNewest] once there is a network that may be used. */
    private val schedule: (wifiOnly: Boolean) -> Unit,
    private val connection: (address: okhttp3.HttpUrl, certificate: String) -> Nextcloud = { address, certificate -> Nextcloud(address, certificate) },
    private val certificateOf: suspend (String) -> NoirCertificate = { NoirSyncApi.certificateOf(it) },
    private val pauseMs: Long = 2_000,
) {
    private val _state = MutableStateFlow(read())
    val state: StateFlow<CloudState> = _state.asStateFlow()
    private val sending = Mutex()
    private var connecting: Job? = null

    private fun read() = CloudState(
        address = stored.getString("address", null).orEmpty(),
        login = stored.getString("login", null).orEmpty(),
        folder = stored.getString("folder", null).orEmpty(),
        keep = stored.getInt("keep", 7),
        wifiOnly = stored.getBoolean("wifi_only", true),
        lastName = stored.getString("last_name", null).orEmpty(),
        lastAt = stored.getLong("last_at", 0),
    )

    // --- connecting ---

    /** Asks about an unknown certificate first, then opens the page of Nextcloud and waits until the user agreed. */
    fun connect(typed: String, accepted: NoirCertificate? = null) {
        connecting?.cancel()
        _state.update { it.copy(busy = true, problem = null, certificate = null, page = null) }
        connecting = scope.launch {
            try {
                signIn(typed, accepted)
                backupMade()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                DebugLog.w("CloudBackup", "Not connected: ${failure.message}")
                fail(failure)
            } finally {
                _state.update { it.copy(busy = false, page = null) }
            }
        }
    }

    fun cancelConnecting() {
        connecting?.cancel()
        _state.update { it.copy(busy = false, page = null, certificate = null, problem = null) }
    }

    private suspend fun signIn(typed: String, accepted: NoirCertificate?) {
        val address = Nextcloud.addressOf(typed)
        var certificate = ""
        if (address.isHttps) {
            val seen = certificateOf(address.toString())
            if (!seen.trusted) {
                if (accepted?.encoded?.contentEquals(seen.encoded) != true) {
                    _state.update { it.copy(certificate = seen) }
                    return
                }
                certificate = Base64.getEncoder().encodeToString(seen.encoded)
            }
        }
        val cloud = connection(address, certificate)
        val (page, token) = cloud.signIn()
        _state.update { it.copy(page = page.toString()) }
        var login: CloudLogin? = null
        val until = System.currentTimeMillis() + SIGN_IN_MS
        while (login == null) {
            if (System.currentTimeMillis() > until) throw CloudException(CloudProblem.LOGIN)
            delay(pauseMs)
            login = try {
                cloud.signedIn(token)
            } catch (failure: CloudException) {
                // Android may cut the network while the browser is in front.
                if (failure.problem != CloudProblem.UNREACHABLE) throw failure
                null
            }
        }
        val user = cloud.userId(login)
        val folder = "NOIR/" + folderName(Build.MODEL, SecureRandom().nextInt(0x10000))
        cloud.Files(login, user).make(folder)
        val secret = SecretCrypto.encrypt(login.password)
        if (!SecretCrypto.isEncrypted(secret)) throw IOException("The phone could not protect the login")
        stored.edit(commit = true) {
            clear()
            putString("address", address.toString()).putString("certificate", certificate).putString("login", login.name)
            putString("user", user).putString("password", secret).putString("folder", folder)
            putInt("keep", _state.value.keep).putBoolean("wifi_only", _state.value.wifiOnly)
        }
        _state.value = read().copy(busy = true)
    }

    /** The copies in Nextcloud stay. False if the app password there could not be deleted. */
    suspend fun disconnect(): Boolean {
        val (cloud, login) = saved() ?: (null to null)
        stored.edit(commit = true) { clear() }
        _state.value = read()
        return try {
            if (login != null) cloud?.forget(login)
            cloud != null
        } catch (failure: IOException) {
            DebugLog.w("CloudBackup", "The app password stays: ${failure.message}")
            false
        }
    }

    fun change(keep: Int = _state.value.keep, wifiOnly: Boolean = _state.value.wifiOnly) {
        stored.edit { putInt("keep", keep).putBoolean("wifi_only", wifiOnly) }
        _state.update { it.copy(keep = keep, wifiOnly = wifiOnly) }
        if (_state.value.connected) schedule(wifiOnly)
    }

    // --- sending ---

    /** There may be something to send. */
    fun backupMade() {
        if (_state.value.connected) schedule(_state.value.wifiOnly)
    }

    /**
     * Nextcloud can only be connected once encryption is on, but the newest backup may still be from before that.
     * Then [renew] makes a new one, and that is sent.
     */
    suspend fun sendEncrypted(encrypts: suspend () -> Boolean, renew: suspend () -> Boolean): CloudProblem? {
        val problem = sendNewest()
        return if (problem == CloudProblem.NOT_ENCRYPTED && encrypts() && renew()) sendNewest() else problem
    }

    /** Null if the newest backup is in Nextcloud now, or if there is nothing to do. */
    suspend fun sendNewest(): CloudProblem? = sending.withLock {
        if (!_state.value.connected) return null
        try {
            val backup = newest() ?: return null
            if (backup.name != _state.value.lastName) send(backup)
            _state.update { it.copy(problem = null, problemStatus = 0) }
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            DebugLog.w("CloudBackup", "The copy failed: ${failure.message}")
            fail(failure)
        } finally {
            _state.update { it.copy(sending = null) }
        }
    }

    private suspend fun send(backup: BackupEntry) = com.newoether.agora.service.WorkInProgress.during { upload(backup) }

    private suspend fun upload(backup: BackupEntry) {
        val (cloud, login) = saved() ?: throw CloudException(CloudProblem.LOGIN)
        val size = withContext(Dispatchers.IO) { checkedSize(backup) }
        val files = cloud.Files(login, stored.getString("user", null).orEmpty())
        val folder = _state.value.folder
        _state.update { it.copy(sending = 0) }
        files.send(folder, backup.name, size, { open(backup) }) { sent -> _state.update { it.copy(sending = (sent * 100 / size).toInt()) } }
        if (stored.getString("folder", null) != folder) return      // disconnected meanwhile
        val at = System.currentTimeMillis()
        stored.edit { putString("last_name", backup.name).putLong("last_at", at) }
        _state.update { it.copy(lastName = backup.name, lastAt = at) }
        files.list(folder).keys.filter(::isCompleteBackupName).sortedDescending().drop(_state.value.keep.coerceAtLeast(1))
            .forEach { files.delete(folder, it) }
    }

    /** Reads the backup once: providers do not always know the size, and it must be an encrypted one. */
    private fun checkedSize(backup: BackupEntry): Long = open(backup).use { input ->
        val buffer = ByteArray(65536)
        var size = 0L
        // Some providers hand out a few bytes at first, too few to see what it is.
        while (size < 64) {
            val read = input.read(buffer, size.toInt(), buffer.size - size.toInt())
            if (read < 0) break
            size += read
        }
        if (!EncryptedArchive.isEncrypted(buffer.copyOf(size.toInt()))) throw CloudException(CloudProblem.NOT_ENCRYPTED)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            size += read
        }
        size
    }

    private fun saved(): Pair<Nextcloud, CloudLogin>? {
        val address = stored.getString("address", null) ?: return null
        val password = SecretCrypto.decrypt(stored.getString("password", null).orEmpty()).ifEmpty { throw CloudException(CloudProblem.LOGIN) }
        return connection(Nextcloud.addressOf(address), stored.getString("certificate", null).orEmpty()) to
            CloudLogin(stored.getString("login", null).orEmpty(), password)
    }

    private fun fail(failure: Exception): CloudProblem {
        val known = failure as? CloudException
        val problem = known?.problem ?: if (failure is IOException) CloudProblem.UNREACHABLE else CloudProblem.OTHER
        _state.update { it.copy(problem = problem, problemStatus = known?.status ?: 0) }
        return problem
    }

    companion object {
        /** Nextcloud keeps a sign-in open for 20 minutes. */
        private const val SIGN_IN_MS = 20 * 60_000L

        fun preferences(context: Context): SharedPreferences = context.getSharedPreferences("cloud_backup", Context.MODE_PRIVATE)

        /** Every phone has its own folder, so that they do not delete each other's backups. */
        internal fun folderName(model: String, number: Int): String =
            model.map { if (it.isLetterOrDigit() || it in " -") it else ' ' }.joinToString("").trim().replace(Regex(" +"), " ").take(40)
                .ifEmpty { "Phone" } + " %04x".format(number)
    }
}
