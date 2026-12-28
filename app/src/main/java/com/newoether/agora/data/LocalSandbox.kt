package com.newoether.agora.data

import android.content.Context
import com.newoether.agora.NoirApplication
import com.newoether.agora.sandbox.SandboxBackup
import com.newoether.agora.sandbox.SandboxIndex
import com.newoether.agora.sandbox.SandboxManager
import java.io.IOException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream

/** The sandbox of this phone, as exports and imports see it. */
internal class LocalSandbox(private val context: Context) {
    private val backup = SandboxBackup(context.filesDir)
    private val manager: SandboxManager? =
        (context.applicationContext as? NoirApplication)?.requireContainer()?.sandboxManagerFactory?.create()

    private suspend fun <T : Any> whileUnused(changes: Boolean, action: suspend () -> T): T? =
        if (manager == null) action() else manager.whileUnused(changes, action)

    suspend fun bytes(): Long? = if (backup.exists()) backup.bytes() else null

    /** Returns how many files could not be read, or null if a command still runs in the sandbox. */
    suspend fun export(zip: ZipArchiveOutputStream, onProgress: (Float) -> Unit): Int? =
        if (!backup.exists()) 0 else whileUnused(false) { backup.write(zip, context.cacheDir, onProgress = onProgress) }

    fun bytesToUnpack(index: SandboxIndex, replace: Boolean): Long = backup.wanted(index, replace).sumOf { it.bytes }

    fun stage(archive: NativeBackupArchive, index: SandboxIndex, replace: Boolean, onProgress: (Float) -> Unit) =
        backup.stage(archive, index, replace, archive.checkpoint, onProgress)

    suspend fun commit(staged: SandboxBackup.Staged) = withContext(NonCancellable) {
        whileUnused(true) { staged.commit() } ?: run {
            staged.discard()
            throw IOException("A command is still running in it. Stop it, then import the sandbox again.")
        }
    }
}
