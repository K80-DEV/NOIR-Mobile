package com.newoether.agora.sync.noir

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.unifiedpush.android.connector.data.PushMessage

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class NoirPushFlowTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(Dispatchers.Default)
    private val visible = MutableStateFlow(true)
    private val api = mockk<NoirSyncApi>(relaxed = true)
    private val endpoint = NoirPushEndpoint("https://push.test/abc", "key", "auth")

    private class Phone : NoirPushProviders {
        var apps = listOf(NoirPushProvider("app.sunup", "Sunup"))
        val registered = MutableStateFlow(emptyList<Pair<String, String>>())
        val left = MutableStateFlow(0)
        override fun installed() = apps
        override fun register(provider: String, serverKey: String) { registered.value += provider to serverKey }
        override fun unregister() { left.value++ }
    }
    private val phone = Phone()

    private fun store() = NoirSessionStore(context, seal = { "sealed:$it" }, open = { it.removePrefix("sealed:") })
    private val noir by lazy {
        NoirConnection(sync, store(), { emptyList() }, scope, visible, {}, retryFirst = 20)
    }
    private val push by lazy { NoirPush(noir, store(), phone, scope) }

    private val sync = mockk<NoirSyncCoordinator>(relaxed = true)

    @Before fun setUp() {
        context.getSharedPreferences("noir_session", Context.MODE_PRIVATE).edit().clear().commit()
        every { sync.secrets.state } returns MutableStateFlow(NoirSecretsState())
        mockkObject(NoirSyncApi.Companion)
        every { NoirSyncApi.connect(any(), any()) } returns api
        every { api.address } returns "https://noir.test"
        every { api.sessionToken } returns "secret-token"
        coEvery { api.signIn(any(), any()) } returns NoirPage("account", emptyList())
        coEvery { api.approvals(any(), any()) } coAnswers { awaitCancellation() }
        coEvery { api.pushInfo() } returns NoirPushInfo("server-key")
        coEvery { api.registerPush(any(), any()) } returns NoirPushReply(registered = true)
    }

    @After fun tearDown() {
        scope.cancel()
        unmockkObject(NoirSyncApi.Companion)
    }

    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(20_000, block) }
    private suspend fun start() {
        noir.signIn("https://noir.test", byteArrayOf(1), "owner", "pw", true)
        noir.setBackground(true)
        push.choose("app.sunup")
        phone.registered.first { it.isNotEmpty() }
    }
    private suspend fun ready() {
        start()
        push.onEndpoint(endpoint)
        push.state.first { it == NoirPushState.Ready }
    }

    @Test fun theOwnConnectionStaysUntilTheServerHasThePhone() = test {
        start()
        assertEquals("app.sunup" to "server-key", phone.registered.value.first())
        assertFalse(noir.pushReady.value)
        push.onEndpoint(endpoint)
        push.state.first { it == NoirPushState.Ready }
        assertTrue(noir.pushReady.value)
        coVerify { api.registerPush(endpoint, null) }
        assertTrue("known after a restart", store().pushReady)
    }

    @Test fun nothingHappensWithoutTheUsersChoice() = test {
        noir.signIn("https://noir.test", byteArrayOf(1), "owner", "pw", true)
        noir.setBackground(true)
        push.state.value
        delay(300)
        assertTrue(phone.registered.value.isEmpty())
        // Some push app offers an address that nobody asked for.
        push.onEndpoint(endpoint)
        delay(300)
        coVerify(exactly = 0) { api.registerPush(any(), any()) }
        assertFalse(noir.pushReady.value)
    }

    @Test fun aServerInTheOwnNetworkNeedsTheOwner() = test {
        coEvery { api.registerPush(any(), null) } returns NoirPushReply(host = "192.168.1.5:8080", canAllow = true)
        start()
        push.onEndpoint(endpoint)
        assertEquals(NoirPushState.NeedsOwner("192.168.1.5:8080", true), push.state.first { it is NoirPushState.NeedsOwner })
        assertFalse(noir.pushReady.value)
        push.allow("192.168.1.5:8080")
        push.state.first { it == NoirPushState.Ready }
        coVerify(exactly = 1) { api.registerPush(endpoint, "192.168.1.5:8080") }
    }

    @Test fun turningItOffTellsThePushAppAndTheServer() = test {
        ready()
        push.choose(null)
        push.state.first { it == NoirPushState.Off }
        phone.left.first { it == 1 }
        assertFalse(noir.pushReady.value)
        coVerify(timeout = 5_000) { api.removePush() }
        assertNull(store().pushProvider)
    }

    @Test fun signingOutEndsIt() = test {
        ready()
        noir.signOut()
        push.state.first { it == NoirPushState.Off }
        phone.left.first { it == 1 }
        assertFalse(store().pushReady)
    }

    @Test fun whatWorkedSurvivesAnUnreachableServerButNotAMissingApp() = test {
        ready()
        coEvery { api.pushInfo() } throws IOException("no VPN")
        push.retry()
        delay(300)
        assertEquals(NoirPushState.Ready, push.state.value)
        phone.apps = emptyList()
        push.retry()
        assertEquals(NoirPushState.Reason.PROVIDER_GONE, (push.state.first { it is NoirPushState.Failed } as NoirPushState.Failed).reason)
        assertFalse(noir.pushReady.value)
    }

    @Test fun anOlderServerSaysSo() = test {
        coEvery { api.pushInfo() } throws NoirHttpException(404, "")
        noir.signIn("https://noir.test", byteArrayOf(1), "owner", "pw", true)
        noir.setBackground(true)
        push.choose("app.sunup")
        assertEquals(NoirPushState.Failed(NoirPushState.Reason.SERVER_TOO_OLD), push.state.first { it is NoirPushState.Failed })
    }

    @Test fun aPushAppThatStopsBringsTheOwnConnectionBack() = test {
        ready()
        assertTrue(push.onLost(NoirPushState.Reason.PROVIDER))
        assertFalse(noir.pushReady.value)
        assertFalse("told only once", push.onLost(NoirPushState.Reason.PROVIDER))
    }

    @Test fun aPushedRequestExpiresAndTheServersListReplacesIt() = test {
        ready()
        visible.value = false
        delay(200)
        noir.pushed(NoirApproval("a1", "run_shell", "owner", "ls", 1, 1))
        assertEquals(1, noir.approvals.value.size)
        noir.approvals.first { it.isEmpty() }
        noir.pushed(NoirApproval("a2", "run_shell", "owner", "", 1, 200))
        val whole = NoirApproval("a2", "run_shell", "owner", "x".repeat(500), 1, 190)
        coEvery { api.approvals(any(), 0) } returns NoirApprovals(listOf(whole), allowAll = false, canAllowAll = true)
        visible.value = true
        noir.approvals.first { it == listOf(whole) }
    }

    @Test fun onlyMessagesFromTheServerCountAndALongCommandCannotBeApprovedUnseen() {
        val text = """{"type":"command","id":"a1","tool":"run_shell","user":"owner","until":2000,"new":1}""".toByteArray()
        assertNull(NoirPushMessage.read(PushMessage(text, false)))
        assertNull(NoirPushMessage.read(PushMessage("nonsense".toByteArray(), true)))
        val long = """{"type":"long_task","status":"paused","chat":"c1","title":"Photos","text":"PIN?"}""".toByteArray()
        val waits = NoirPushMessage.read(PushMessage(long, true))!!
        assertEquals(listOf("paused", "c1", "Photos", "PIN?"), listOf(waits.status, waits.chat, waits.title, waits.text))
        assertNull(waits.approval(now = 1))
        val request = NoirPushMessage.read(PushMessage(text, true))!!.approval(now = 1_900)!!
        assertEquals(100, request.left)
        assertFalse(NoirApprovalNotifier.showsAll(request.preview))
        NoirApprovalNotifier.post(context, request)
        val actions = context.getSystemService(NotificationManager::class.java).activeNotifications.single().notification.actions
        assertEquals(1, actions.size)
        assertEquals("a phone with a wrong clock still shows it", 30, NoirPushMessage("command", "a", until = 5).approval(now = 9_000)!!.left)
    }
}
