package com.newoether.agora.update

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.util.UpdateApk
import com.newoether.agora.util.UpdateInfo
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class AppUpdaterTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = PreferenceDataStoreFactory.create(scope = scope) { File(context.cacheDir, "${UUID.randomUUID()}.preferences_pb") }
    private val preferences = UpdatePreferences(store, scope)
    private val steps = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val file = mockk<UpdateFile>(relaxed = true)
    private val installer = mockk<UpdateInstaller>(relaxed = true)
    private val notify = mockk<UpdateNotifier>(relaxed = true)
    private var newer = emptyList<UpdateInfo>()
    private var backupWorks = true
    @Volatile private var busy = false
    private var waited = 0
    private val day = 24 * 3600_000L
    private val now = 100 * day

    private val updater = AppUpdater(
        context, preferences, scope,
        backup = { steps += "backup $it"; backupWorks }, busy = { busy },
        file = file, installer = installer, find = { newer }, now = { now }, notify = notify, inFront = { false }, waiting = { waited++ },
    )

    init {
        coEvery { file.fetch(any(), any()) } answers { steps += "download" }
        every { file.isNewerNoir() } answers { steps += "check"; true }
        coEvery { installer.install(any(), any(), any()) } answers {
            thirdArg<() -> Boolean>()().also { if (it) steps += "install ${firstArg<UpdateMethod>()}" }
        }
    }

    @After fun tearDown() = scope.cancel()

    private fun version(number: String, days: Int, security: Boolean = false, apk: Boolean = true) = UpdateInfo(
        number, "https://github.com/$number", "", UpdateApk("https://github.com/a.apk", 1, null).takeIf { apk }, now - days * day, security,
    )

    private fun pick(settings: UpdateSettings, vararg versions: UpdateInfo) = AppUpdater.pick(versions.toList(), settings, now)?.version

    @Test
    fun theNewestVersionThatWasOutLongEnoughIsTaken() {
        val on = UpdateSettings(automatic = true, waitDays = 3)
        val all = arrayOf(version("0.9.10", 1), version("0.9.9", 3), version("0.9.2", 30), version("1.0", 50, apk = false))
        assertEquals("0.9.9", pick(on, *all))
        assertEquals("0.9.10", pick(on.copy(waitDays = 0), *all))
        assertNull(pick(on.copy(waitDays = 60), *all))
        assertNull(pick(on.copy(automatic = false), *all))
        assertNull(pick(on.copy(tried = "0.9.9"), *all))
    }

    @Test
    fun onlyTheLatestSecurityUpdateSkipsTheWait() {
        val all = arrayOf(version("0.9.4", 0), version("0.9.3", 0, security = true), version("0.9.2", 1, security = true))
        val off = UpdateSettings()
        assertTrue(off.security && !off.automatic)
        assertEquals("0.9.3", pick(off, *all))
        assertEquals("0.9.3", pick(off.copy(automatic = true, waitDays = 7), *all))
        assertEquals("0.9.4", pick(off.copy(automatic = true, waitDays = 0), *all))
        assertEquals("0.9.3", pick(off.copy(method = UpdateMethod.BROWSER, automatic = true, waitDays = 0), *all))
        assertNull(pick(off.copy(security = false), *all))
        // A refused security update comes back the next day.
        assertNull(pick(off.copy(tried = "0.9.3", triedAt = now - day / 2), *all))
        assertEquals("0.9.3", pick(off.copy(tried = "0.9.3", triedAt = now - day), *all))
    }

    @Test
    fun anUpdateIsCheckedAndBackedUpBeforeItIsInstalled() = runBlocking {
        assertTrue(updater.automatic(version("0.9", 0, security = true)))
        assertEquals(listOf("download", "check", "backup 3", "install SYSTEM"), steps)
        assertEquals("0.9", preferences.current().tried)
        // The next try soon after does not push an older backup out.
        updater.automatic(version("0.9", 0, security = true))
        assertEquals(1, steps.count { it.startsWith("backup") })
    }

    @Test
    fun workThatBeginsAtTheLastMomentIsNotCutOff() = runBlocking {
        every { file.file } answers { busy = true; File("a.apk") }
        assertFalse(updater.automatic(version("0.9", 0, security = true)))
        assertTrue(steps.none { it.startsWith("install") })
        assertEquals(1, waited)
        assertNull(updater.step.value)
        verify { notify.notInstalled() }
        // It is tried again soon, with the backup that was already made.
        assertEquals("", preferences.current().tried)
        every { file.file } returns File("a.apk")
        busy = false
        assertTrue(updater.automatic(version("0.9", 0, security = true)))
        assertEquals("install SYSTEM", steps.last())
        assertEquals(1, steps.count { it.startsWith("backup") })
    }

    @Test
    fun aTapInstallsWhateverTheAiDoes() = runBlocking {
        busy = true
        updater.start(version("0.9", 0), withBackup = false)
        kotlinx.coroutines.withTimeout(5_000) { while (steps.lastOrNull() != "install SYSTEM") kotlinx.coroutines.delay(10) }
    }

    @Test
    fun withoutABackupNothingIsInstalled() = runBlocking {
        backupWorks = false
        updater.automatic(version("0.9", 0, security = true))
        assertTrue(steps.none { it.startsWith("install") })
        assertTrue(updater.step.value is UpdateStep.Failed)
        verify { notify.failed(any()) }
        assertEquals("", preferences.current().tried)
    }

    @Test
    fun aStrangeFileIsDeletedAndALostNetworkIsNoFailure() = runBlocking {
        every { file.isNewerNoir() } returns false
        updater.automatic(version("0.9", 0, security = true))
        verify { file.clear() }
        assertEquals(listOf("download"), steps)
        coEvery { file.fetch(any(), any()) } throws IOException("gone")
        assertTrue(updater.automatic(version("0.9.1", 0, security = true)))
        assertNull(updater.step.value)
        coVerify(exactly = 0) { installer.install(any(), any(), any()) }
    }

    @Test
    fun aChangeOfMindDuringTheDownloadCounts() = runBlocking {
        updater.automatic(version("0.9", 9))
        assertFalse(steps.any { it.startsWith("install") })
    }

    @Test
    fun withTheBrowserASecurityUpdateIsAnnouncedOnceADay() = runBlocking {
        preferences.change { it.copy(method = UpdateMethod.BROWSER) }
        newer = listOf(version("0.9", 0, security = true))
        assertNull(updater.due())
        assertNull(updater.due())
        verify(exactly = 1) { notify.security(newer.single()) }
    }

    @Test
    fun aSecurityUpdateDoesNotWaitForShizuku() = runBlocking {
        preferences.change { it.copy(method = UpdateMethod.SHIZUKU, automatic = true, waitDays = 0) }
        every { installer.shizukuReady() } returns false
        newer = listOf(version("0.9", 0))
        assertNull(updater.due())
        newer = listOf(version("0.9", 0, security = true))
        updater.automatic(updater.due()!!)
        assertEquals("install SYSTEM", steps.last())
        every { installer.shizukuReady() } returns true
        updater.automatic(newer.single())
        assertEquals("install SHIZUKU", steps.last())
    }
}
