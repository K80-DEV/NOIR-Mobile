package com.newoether.agora.phone

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.viewmodel.GenerationContext
import com.newoether.agora.viewmodel.ShellActionDetail
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import rikka.shizuku.Shizuku

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SheveryTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @After fun tearDown() = unmockkAll()

    private fun install(app: PrivilegeApp) = shadowOf(this.app.packageManager).installPackage(
        PackageInfo().apply { packageName = app.packageName; applicationInfo = ApplicationInfo().apply { packageName = app.packageName } },
    )

    private fun running(answer: Boolean) {
        mockkStatic(Shizuku::class)
        every { Shizuku.pingBinder() } returns answer
    }

    @Test fun eitherAppIsEnough() {
        running(false)
        assertFalse(PhonePermissions(app, mockk(relaxed = true)).granted("shizuku").getValue("shizuku_installed"))
        install(PrivilegeApp.SHEVERY)
        assertTrue(PhonePermissions(app, mockk(relaxed = true)).granted("shizuku").getValue("shizuku_installed"))
        assertTrue(PrivilegeApp.available(app))
        unmockkAll()
        running(true)
        assertTrue("one under another name", PrivilegeApp.running())
    }

    private fun context(shell: Boolean) = mockk<GenerationContext>(relaxed = true) {
        every { shellEnabled } returns shell
        every { phoneEnabled } returns false
        every { disabledToolGroups } returns emptySet()
        every { conversationId } returns "c"
    }

    private val good = """{"id":"battery","name":"Battery\\nid=evil","description":"Shows it","action":"dumpsys battery\\r\\n","page":"<p>window.Shizuku</p>"}"""

    @Test fun aModuleIsPackedAndGivenToShevery() = runBlocking {
        var allow = false
        var front = true
        val seen = mutableListOf<ShellActionDetail?>()
        val tool = SheveryModuleTool(app, { _, _, _, detail, _ -> seen += detail; allow }, { front })
        assertTrue("without Shevery", tool.definitions(context(true)).isEmpty())
        install(PrivilegeApp.SHEVERY)
        assertTrue("without the right to run commands", tool.definitions(context(false)).isEmpty())
        assertTrue(tool.execute("shevery_module", good, context(false)).startsWith("Error"))
        assertEquals("shevery_module", tool.definitions(context(true)).single().function.name)
        for (bad in listOf("no", "{}", """{"id":"../x","name":"n","action":"id"}""", """{"id":"battery","name":"n"}""")) assertTrue(tool.execute("shevery_module", bad, context(true)).startsWith("Error"))
        assertTrue(seen.isEmpty())
        assertTrue(tool.execute("shevery_module", good, context(true)).startsWith("Error: the user did not allow"))
        assertTrue("the user reads the script", "dumpsys battery" in (seen.single() as ShellActionDetail.Write).content)
        assertNull(shadowOf(app).nextStartedActivity)
        allow = true
        front = false
        assertTrue(tool.execute("shevery_module", good, context(true)).startsWith("Error: Shevery can only ask"))
        val module = SheveryModule("battery", "Battery\nid=evil", "", "Shows it", "dumpsys battery\r\n", "", "<p>window.Shizuku</p>")
        assertNull(module.problem)
        val file = File(app.cacheDir, "m.zip").also(module::write)
        ZipFile(file).use { zip ->
            fun read(name: String) = zip.getInputStream(zip.getEntry(name)).reader().readText()
            assertEquals("#!/system/bin/sh\ndumpsys battery\n", read("action.sh"))
            assertEquals(listOf("id", "name", "version", "versionCode", "author", "description", "usesShellBridge"), read("module.prop").trim().lines().map { it.substringBefore('=') })
            assertEquals("<p>window.Shizuku</p>", read("webui/index.html"))
        }
    }

    @Test fun theRequestForHelpWaitsInAChat() {
        val shared = com.newoether.agora.shareIntentPayload(SetupHelp.message(app, "Please help."))!!
        assertTrue(shared.text!!.startsWith("Please help.\n\nNotes for you") && shared.uris.isEmpty())
    }

    @Test fun nothingIsSentToSheveryWithoutAToken() = runBlocking {
        running(false)
        install(PrivilegeApp.SHEVERY)
        val starter = SheveryStarter(app)
        assertFalse(starter.isOn)
        starter.startIfNeeded()
        assertTrue(shadowOf(app).broadcastIntents.none { it.component?.packageName == PrivilegeApp.SHEVERY.packageName })
        assertTrue(starter.set(null))
        assertFalse(starter.isOn)
    }
}
