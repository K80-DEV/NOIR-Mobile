package com.newoether.agora.sync.noir

import android.content.Context
import com.newoether.agora.sandbox.SandboxManager
import com.newoether.agora.util.DebugLog
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/** What the sandbox page shows. [waiting] deletions need an answer. [problem] is what the server said. */
internal data class SandboxFilesState(
    val on: Boolean = false, val asks: Boolean = true, val busy: Boolean = false, val done: Boolean = false, val waiting: Int = 0, val problem: String? = null,
)

/** The home folder of the sandbox, the same on this phone and on the NOIR server. Off until the user turns it on. */
internal class NoirSandboxFiles(
    context: Context,
    private val account: () -> NoirAccount?,
    private val manager: () -> SandboxManager,
    private val scope: CoroutineScope,
    private val tell: (Int) -> Unit,
) {
    private val kept = context.getSharedPreferences("noir_sandbox_files", Context.MODE_PRIVATE)
    private val stateFile = File(context.noBackupFilesDir, "sandbox-files.json")
    private val _state = MutableStateFlow(SandboxFilesState(kept.getBoolean(ON, false), kept.getBoolean(ASKS, true)))
    val state: StateFlow<SandboxFilesState> = _state.asStateFlow()
    private val running = Mutex()

    fun turn(on: Boolean) {
        kept.edit().putBoolean(ON, on).apply()
        _state.update { it.copy(on = on, problem = null, waiting = 0, done = false) }
        if (on) start() else tell(0)
    }

    fun ask(on: Boolean) {
        kept.edit().putBoolean(ASKS, on).apply()
        _state.update { it.copy(asks = on) }
        if (!on) start()
    }

    /** What happens to the deletions that wait: also delete on the other side, or bring the files back. */
    fun answer(delete: Boolean) {
        val id = account()?.id ?: return
        scope.launch(Dispatchers.IO) {
            running.lock()
            try { files(null).answer(id, delete) } finally { running.unlock() }
            _state.update { it.copy(waiting = 0) }
            tell(0)
            start()
        }
    }

    /** Does not wait for the files, so that chats never wait for them either. */
    fun start() {
        if (!_state.value.on || account() == null) return
        scope.launch(Dispatchers.IO) {
            if (!running.tryLock()) return@launch
            try {
                _state.update { it.copy(busy = true) }
                while (_state.value.on) {
                    val now = account() ?: break
                    val result = files(now.api).sync(now.id)
                    val before = _state.value.waiting
                    _state.update { it.copy(done = result != null && !result.more, waiting = result?.waiting ?: it.waiting, problem = null) }
                    if (result != null && result.waiting != before) tell(result.waiting)
                    if (result?.more != true) break
                    // Room for commands that wait
                    delay(2_000)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                DebugLog.w("NoirSandboxFiles", "The sandbox files did not sync", failure)
                val old = (failure as? NoirHttpException)?.status == 404
                _state.update { it.copy(done = false, problem = if (old) "" else failure.message.orEmpty()) }
            } finally {
                _state.update { it.copy(busy = false) }
                running.unlock()
            }
        }
    }

    private fun files(api: NoirSyncApi?): SandboxFilesSync {
        val sandbox = manager()
        val home = sandbox.getSandboxHomeDir() ?: throw IOException("There is no sandbox on this phone.")
        return SandboxFilesSync(home, stateFile, NoirSandboxRemote(api), { work -> sandbox.whileUnused { work(); true } == true }, { _state.value.asks })
    }

    private companion object {
        const val ON = "on"
        const val ASKS = "asks"
    }
}

internal class NoirSandboxRemote(private val api: NoirSyncApi?) : SandboxRemote {
    private val server get() = checkNotNull(api)

    override suspend fun list(): SandboxListing = server.sandboxFiles().let { found ->
        SandboxListing(found.files, found.leftOut, found.id, found.skipped)
    }

    override suspend fun fetch(path: String): ByteArray = try {
        server.sandboxFile(path)
    } catch (failure: NoirHttpException) {
        // Changed or gone since the list. The next round sees it.
        if (failure.status == 404 || failure.status == 413) ByteArray(0) else throw failure
    }

    override suspend fun put(path: String, bytes: ByteArray, file: SandboxFile, base: String) = unlessRefused { server.putSandboxFile(path, bytes, file, base) }

    override suspend fun delete(path: String, base: String) = unlessRefused { server.deleteSandboxFile(path, base) }

    /** One file with a name that the server does not take must not stop the others. */
    private suspend fun unlessRefused(act: suspend () -> Unit): Boolean = try {
        act()
        true
    } catch (failure: NoirHttpException) {
        if (failure.status == 409 || failure.status == 400) false else throw failure
    }
}
