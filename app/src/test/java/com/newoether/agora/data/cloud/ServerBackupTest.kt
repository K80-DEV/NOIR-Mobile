package com.newoether.agora.data.cloud

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.data.BackupEntry
import com.newoether.agora.sync.noir.NoirAccount
import com.newoether.agora.sync.noir.NoirBackupPart
import com.newoether.agora.sync.noir.NoirHttpException
import com.newoether.agora.sync.noir.NoirStoredBackup
import com.newoether.agora.sync.noir.NoirStoredBackups
import com.newoether.agora.sync.noir.NoirSyncApi
import io.mockk.coEvery
import io.mockk.mockk
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ServerBackupTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val stored = ServerBackup.preferences(app)
    private val folder = File(app.cacheDir, "restore-test")
    private val scope = CoroutineScope(Dispatchers.Default)
    private val files = ConcurrentHashMap<String, ByteArray>()
    private val parts = ConcurrentHashMap<String, ByteArray>()
    private val sent = CopyOnWriteArrayList<Pair<Long, Int>>()
    private val planned = CopyOnWriteArrayList<Boolean>()
    private val ended = CopyOnWriteArrayList<Exception>()
    private var trouble: () -> Exception? = { null }
    private var newest: Pair<String, ByteArray>? = null
    private val api = mockk<NoirSyncApi>()
    private var account: NoirAccount? = NoirAccount(api, "account-1", "me", saved = true)
    private val data = "NOIRENC1".toByteArray() + ByteArray(3_500) { (it * 7).toByte() }
    private val name = "NOIR_backup_2026-12-01_03-30-00.noir"

    private fun all() = NoirStoredBackups(files.map { NoirStoredBackup("Phone", it.key, it.value.size.toLong(), 1) }, 1, 2)

    @Before fun server() {
        stored.edit().clear().commit()
        folder.deleteRecursively()
        coEvery { api.backupPiece(any(), any(), any(), any(), any(), any()) } answers {
            trouble()?.let { throw it }
            val (id, size, at) = Triple(arg<String>(1), arg<Long>(2), arg<Long>(3))
            val bytes = arg<ByteArray>(5)
            if (files.containsKey(id)) return@answers NoirBackupPart(size, true)
            val have = parts[id] ?: ByteArray(0)
            if (bytes.isEmpty() || have.size.toLong() != at) return@answers NoirBackupPart(have.size.toLong(), false)
            sent += at to bytes.size
            val now = have + bytes
            if (now.size.toLong() == size) files[id] = now.also { parts.remove(id) } else parts[id] = now
            NoirBackupPart(now.size.toLong(), now.size.toLong() == size)
        }
        coEvery { api.backups() } answers { trouble()?.let { throw it }; all() }
        coEvery { api.deleteBackup(any(), any()) } answers { files.remove(arg<String>(1)); all() }
        coEvery { api.fetchBackup(any(), any(), any(), any()) } answers {
            val file = arg<File>(2)
            file.appendBytes(files.getValue(arg(1)).drop(file.length().toInt()).toByteArray())
        }
    }

    @After fun close() {
        scope.cancel()
    }

    private fun backup() = ServerBackup(
        stored, scope, account = { account }, failed = { _, failure -> ended += failure },
        newest = { newest?.let { BackupEntry(it.first, 1, Uri.EMPTY, null) } }, open = { newest!!.second.inputStream() },
        schedule = { planned += it }, folder = folder, piece = 1_000, pauseMs = 1,
    )

    private fun wait(backup: ServerBackup, until: (ServerBackupState) -> Boolean) = runBlocking { withTimeout(10_000) { backup.state.first(until) } }

    private fun on() = backup().also { it.turn(true); wait(it) { s -> s.on } }

    private fun send(backup: ServerBackup) = runBlocking { backup.sendEncrypted({ false }, { false }) }

    @Test
    fun `an encrypted backup arrives in pieces and is sent once`() {
        newest = name to data
        assertNull("it is off", send(backup()))
        assertTrue(files.isEmpty())
        val backup = on()
        // The plan is made right after the state says that it is on.
        runBlocking { withTimeout(10_000) { while (planned.isEmpty()) delay(5) } }
        assertEquals(listOf(true), planned.toList())
        assertNull(send(backup))
        assertArrayEquals(data, files[name])
        assertEquals(listOf(0L to 1000, 1000L to 1000, 2000L to 1000, 3000L to 508), sent.toList())
        files.clear()
        assertNull(send(backup))
        assertTrue("it was there already", files.isEmpty())
        assertEquals(name, backup().state.value.lastName)
    }

    @Test
    fun `it goes on where the connection broke`() {
        newest = name to data
        val backup = on()
        parts[name] = data.copyOf(1_500)
        var left = 2
        trouble = { if (left-- > 0) IOException("gone") else null }
        assertNull(send(backup))
        assertArrayEquals(data, files[name])
        assertEquals(1_500L, sent.first().first)
        // For longer: the work is repeated later.
        files.clear()
        newest = name.replace("01_03", "02_03") to data
        trouble = { IOException("gone") }
        assertEquals(ServerProblem.UNREACHABLE, send(backup))
    }

    @Test
    fun `nothing readable leaves the phone`() {
        newest = name to ByteArray(500)
        val backup = on()
        assertEquals(ServerProblem.NOT_ENCRYPTED, send(backup))
        assertTrue(sent.isEmpty())
        assertNull(runBlocking { backup.sendEncrypted({ true }, { newest = name to data; true }) })
        assertArrayEquals(data, files[name])
    }

    @Test
    fun `another account gets nothing until the user says so`() {
        newest = name to data
        val backup = on()
        account = NoirAccount(api, "account-2", "somebody", saved = true)
        assertEquals(ServerProblem.LOGIN, send(backup))
        account = null
        assertEquals(ServerProblem.LOGIN, send(backup))
        assertTrue(sent.isEmpty())
        account = NoirAccount(api, "account-1", "me", saved = true)
        for ((status, problem) in mapOf(401 to ServerProblem.LOGIN, 404 to ServerProblem.OLD_SERVER, 403 to ServerProblem.OFF, 507 to ServerProblem.SPACE)) {
            trouble = { NoirHttpException(status, "no") }
            assertEquals(problem, send(backup))
        }
        assertTrue("the connection hears of it", ended.any { (it as? NoirHttpException)?.status == 401 })
    }

    @Test
    fun `by hand and back again`() = runBlocking {
        val backup = backup()
        backup.backUpNow { newest = name to data; true }
        val item = wait(backup) { !it.items.isNullOrEmpty() && !it.busy }.items!!.single()
        assertFalse(backup.state.value.on)
        val fetched = CompletableDeferred<Uri>()
        folder.mkdirs()
        File(folder, "old.noir").writeText("x")
        File(folder, "$name.part").writeBytes(data.copyOf(700))
        while (fetched.isActive) {
            backup.fetch(item) { fetched.complete(it) }
            kotlinx.coroutines.delay(20)
        }
        assertArrayEquals(data, File(fetched.await().path!!).readBytes())
        assertEquals(listOf(name), folder.list()!!.toList())
        // What is not encrypted is not handed to the import.
        files[name] = ByteArray(data.size)
        wait(backup) { !it.busy }
        kotlinx.coroutines.delay(50)
        backup.fetch(item) { error("must not arrive") }
        wait(backup) { it.problem != null }
        assertTrue(folder.list()!!.isEmpty())
    }
}
