package com.newoether.agora.ui.settings.datacontrol

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.R
import com.newoether.agora.service.ImportSession
import com.newoether.agora.sync.noir.NoirCertificate
import com.newoether.agora.sync.noir.NoirSyncApi
import java.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ImportAndCertificateDialogTest {
    @get:Rule val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val certificate = Base64.getDecoder().decode(
        "MIIBljCCATugAwIBAgIUTAOrQbQW0Us3AYiMWzqclf41Zh0wCgYIKoZIzj0EAwIwFDESMBAGA1UEAwwJbm9pci5ob21lMCAXDTI2" +
            "MTIyMzEzMjkwN1oYDzIxMjYxMTI5MTMyOTA3WjAUMRIwEAYDVQQDDAlub2lyLmhvbWUwWTATBgcqhkjOPQIBBggqhkjOPQMBBwNC" +
            "AATZIu186ZNA8rRtQ3PzowfP4+5qXYWwnMynxYXt3qTQTj+M0VIchaYJyeKtn7p5NnOhZJY3sQ1Dmt6GQTl1nwm0o2kwZzAdBgNV" +
            "HQ4EFgQULnI9ah2zng3JZeDavxcYucbxL5gwHwYDVR0jBBgwFoAULnI9ah2zng3JZeDavxcYucbxL5gwDwYDVR0TAQH/BAUwAwEB" +
            "/zAUBgNVHREEDTALgglub2lyLmhvbWUwCgYIKoZIzj0EAwIDSQAwRgIhAOS9f9/EjJuL20i6vZAVMdBCbkqOOyULvVxBVF4jgIMM" +
            "AiEA6WLqvi00KKEwpi92Dpj0OSW/K6gz3BOSZ+cSHqWu03c=",
    )

    private fun text(id: Int) = compose.onNodeWithText(context.getString(id))
    private fun missing(id: Int) = text(id).assertDoesNotExist()

    @Test fun publicCertificateOnlyConfirmsTheAddress() {
        var accepted = 0
        compose.setContent { NoirCertificateDialog(NoirCertificate("https://noir.home/", certificate, true), false, {}, { accepted++ }) }
        text(R.string.noir_certificate_secure_title).assertIsDisplayed()
        compose.onNodeWithText("https://noir.home/").assertIsDisplayed()
        compose.onNodeWithText(NoirSyncApi.fingerprint(certificate)).assertIsDisplayed()
        missing(R.string.noir_certificate_unverified)
        missing(R.string.noir_certificate_compare)
        text(R.string.noir_certificate_continue).performClick()
        compose.runOnIdle { assertEquals(1, accepted) }
    }

    @Test fun ownCertificateWarnsAndAsksToCompare() {
        compose.setContent { NoirCertificateDialog(NoirCertificate("https://noir.home/", certificate, false), false, {}, {}) }
        text(R.string.noir_certificate_unverified).assertExists()
        text(R.string.noir_certificate_compare).assertExists()
        compose.onNodeWithText(NoirSyncApi.fingerprint(certificate)).assertExists()
        text(R.string.noir_certificate_accept).assertIsDisplayed()
        missing(R.string.noir_certificate_secure_title)
    }

    @Test fun importCanBeCancelledUntilItSaves() {
        val session = ImportSession(context, inForeground = { true }, keepAlive = {})
        val save = CompletableDeferred<Unit>()
        val saving = CompletableDeferred<Unit>()
        session.start(canCancel = true) { save.await(); session.beginWriting(); saving.complete(Unit); awaitCancellation() }
        compose.setContent { ImportStatus(session) {} }
        text(R.string.import_background_info).assertExists()
        text(R.string.cancel).assertExists()
        save.complete(Unit)
        runBlocking { saving.await() }
        compose.waitForIdle()
        missing(R.string.cancel)
    }

    @Test fun missedResultIsShownOnce() {
        val session = ImportSession(context, inForeground = { true }, keepAlive = {})
        session.report("Import failed: no space", screenAlive = false)
        compose.setContent { ImportStatus(session) {} }
        compose.onNodeWithText("Import failed: no space").assertIsDisplayed()
        text(R.string.ok).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Import failed: no space").assertDoesNotExist()
    }
}
