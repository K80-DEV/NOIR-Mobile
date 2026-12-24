package com.newoether.agora.sync.noir

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class NoirConnectionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(Dispatchers.Default)
    private val visible = MutableStateFlow(true)
    private val api = mockk<NoirSyncApi>(relaxed = true)
    private val sync = mockk<NoirSyncCoordinator>(relaxed = true)
    private val keys = MutableStateFlow(NoirSecretsState())
    private val secrets = mockk<NoirSecrets>(relaxed = true)
    private var agent = ""
    private val command = NoirApproval("a1", "run_shell", "owner", "command: ls", 1, 290)

    @Before fun setUp() {
        context.getSharedPreferences("noir_session", Context.MODE_PRIVATE).edit().clear().commit()
        every { sync.secrets } returns secrets
        every { secrets.state } returns keys
        mockkObject(NoirSyncApi.Companion)
        every { NoirSyncApi.connect(any(), any()) } returns api
        every { api.address } returns "https://noir.test"
        every { api.sessionToken } returns "secret-token"
        coEvery { api.signIn(any(), any()) } returns NoirPage("account", emptyList(), agent = "Mara")
        coEvery { api.approvals(any(), any()) } coAnswers {
            if (firstArg<List<String>>().isEmpty()) NoirApprovals(listOf(command), allowAll = false, canAllowAll = true)
            else awaitCancellation()
        }
    }

    @After fun tearDown() {
        scope.cancel()
        unmockkObject(NoirSyncApi.Companion)
    }

    private fun store(encrypts: Boolean = true) = NoirSessionStore(context,
        seal = { if (encrypts) "sealed:" + it.reversed() else null }, open = { it.removePrefix("sealed:").reversed() })

    private fun connection(store: NoirSessionStore = store()) =
        NoirConnection(sync, store, { listOf("chat") }, scope, visible, { agent = it }, retryFirst = 20)

    private suspend fun NoirConnection.signIn(stay: Boolean = true) = signIn("https://noir.test", byteArrayOf(1), "owner", "pw", stay)
    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(20_000, block) }

    @Test fun commandArrivesIsAnsweredOnceAndLeavesTheList() = test {
        val noir = connection()
        noir.signIn()
        assertEquals("Mara", agent)
        assertEquals(command, noir.approvals.first { it.isNotEmpty() }.single())
        assertEquals(false, noir.allowAll.first { it != null })
        assertEquals(NoirAnswer.SENT, noir.answer("a1", approve = false))
        coVerify(exactly = 1) { api.decide("a1", false) }
        assertTrue(noir.approvals.value.isEmpty())
        coEvery { api.decide(any(), any()) } throws NoirHttpException(409, "")
        assertEquals(NoirAnswer.GONE, noir.answer("a1", approve = true))
    }

    @Test fun keySyncGoesOnWithThePasswordOfANewSignIn() = test {
        connection().signIn()
        coVerify(exactly = 0) { secrets.turnOn(any(), any(), any()) }
        keys.value = NoirSecretsState(on = true, needsPassword = true)
        coEvery { secrets.turnOn(any(), any(), any()) } throws NoirHttpException(404, "")
        val noir = connection()
        noir.signIn()
        coVerify(exactly = 1) { secrets.turnOn(api, "account", "pw") }
        // A server without key sync must not stop the sign-in.
        assertNotNull(noir.account.value)
    }

    @Test fun nothingIsAskedInTheBackgroundUnlessTheUserTurnedItOn() = test {
        val noir = connection()
        noir.signIn()
        noir.approvals.first { it.isNotEmpty() }
        visible.value = false
        noir.approvals.first { it.isEmpty() }
        noir.setBackground(true)
        noir.approvals.first { it.isNotEmpty() }
    }

    @Test fun endedSessionIsForgottenAndAForbiddenAccountStopsAsking() = test {
        coEvery { api.approvals(any(), any()) } throws NoirHttpException(403, "")
        val noir = connection()
        noir.signIn()
        noir.mayApprove.first { !it }
        assertNotNull(noir.account.value)
        coEvery { api.decide(any(), any()) } throws NoirHttpException(401, "")
        assertEquals(NoirAnswer.FAILED, noir.answer("a1", approve = true))
        assertTrue(noir.expired.value)
        assertNull(noir.account.value)
        assertNull(store().session)
        assertEquals("owner", store().lastServer?.username)
    }

    @Test fun sessionIsRestoredOnlyWhenItWasSavedEncrypted() = test {
        connection().signIn()
        val raw = context.getSharedPreferences("noir_session", Context.MODE_PRIVATE).all.toString()
        assertFalse(raw.contains("secret-token"))
        val again = connection()
        again.awaitRestored()
        assertEquals("account", again.account.value?.id)
        again.signOut()
        assertNull(store().session)

        connection().signIn(stay = false)
        assertNull(store().session)
        val plain = store(encrypts = false)
        connection(plain).signIn()
        assertNull(plain.session)
        assertFalse(context.getSharedPreferences("noir_session", Context.MODE_PRIVATE).all.toString().contains("secret-token"))
    }

    @Test fun automaticSyncRunsOnlyWhenTurnedOn() = test {
        val noir = connection()
        noir.signIn()
        noir.approvals.first { it.isNotEmpty() }
        coVerify(exactly = 0) { sync.syncAll(any(), any(), any(), any()) }
        noir.setAutoSync(true)
        noir.autoStatus.first { it.finished == 1 }
        visible.value = false
        noir.autoStatus.first { it.finished == 2 }
        coVerify(exactly = 1) { sync.syncAll(api, "account", listOf("chat"), true) }
        coVerify(exactly = 1) { sync.syncAll(api, "account", listOf("chat"), false) }
    }

    @Test fun aNotificationOffersApproveOnlyForACommandItShowsWhole() {
        assertTrue(NoirApprovalNotifier.showsAll("ls -la"))
        assertFalse(NoirApprovalNotifier.showsAll("x".repeat(241)))
        assertFalse(NoirApprovalNotifier.showsAll("a\n".repeat(7)))
    }

    /** Runs against a real NOIR server when one is given. */
    @Test fun liveServer() = test {
        val port = System.getenv("NOIR_LIVE_PORT") ?: return@test
        unmockkObject(NoirSyncApi.Companion)
        val noir = connection()
        noir.signIn("https://127.0.0.1:$port", java.io.File(System.getenv("NOIR_LIVE_CERT")).readBytes(),
            "owner", "fixture-password", true)
        assertEquals(false, noir.allowAll.first { it != null })
        noir.setAllowAll(true)
        assertTrue(noir.account.value!!.api.approvals(emptyList(), 0).allowAll)
        noir.setAllowAll(false)
        assertFalse(noir.account.value!!.api.approvals(emptyList(), 0).allowAll)
        assertEquals(NoirAnswer.GONE, noir.answer("missing", true))
        println("LIVE agent=$agent")
        assertTrue(agent.isNotBlank())
        noir.signOut()
        assertNull(noir.account.value)
    }
}
