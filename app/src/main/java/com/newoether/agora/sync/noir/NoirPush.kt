package com.newoether.agora.sync.noir

import android.content.Context
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.unifiedpush.android.connector.UnifiedPush

/** Where the server sends messages for this phone, and what it encrypts them with. */
internal data class NoirPushEndpoint(val url: String, val key: String, val auth: String)

internal data class NoirPushProvider(val id: String, val label: String)

internal sealed interface NoirPushState {
    data object Off : NoirPushState
    data object Connecting : NoirPushState
    data object Ready : NoirPushState

    /** The push server is in the own network. Only the owner can allow it. */
    data class NeedsOwner(val host: String, val canAllow: Boolean) : NoirPushState
    data class Failed(val reason: Reason, val detail: String? = null) : NoirPushState

    enum class Reason { SERVER, SERVER_TOO_OLD, PROVIDER, PROVIDER_GONE, PROVIDER_OPEN, NETWORK }
}

/** The push apps on this phone. */
internal interface NoirPushProviders {
    fun installed(): List<NoirPushProvider>
    fun register(provider: String, serverKey: String)
    fun unregister()
}

internal class UnifiedPushProviders(private val context: Context) : NoirPushProviders {
    override fun installed(): List<NoirPushProvider> = UnifiedPush.getDistributors(context)
        .filter { it != context.packageName }
        .map { id ->
            val label = runCatching {
                context.packageManager.run { getApplicationLabel(getApplicationInfo(id, 0)).toString() }
            }.getOrDefault(id)
            NoirPushProvider(id, label)
        }.sortedBy { it.label.lowercase() }

    override fun register(provider: String, serverKey: String) {
        if (UnifiedPush.getSavedDistributor(context) != provider) {
            // Otherwise the provider before it would keep a registration that nobody uses.
            unregister()
            UnifiedPush.saveDistributor(context, provider)
        }
        UnifiedPush.register(context, INSTANCE, messageForDistributor = "NOIR", vapid = serverKey)
    }

    override fun unregister() = UnifiedPush.unregister(context, INSTANCE)

    private companion object {
        const val INSTANCE = "noir"
    }
}

/**
 * Lets command requests arrive through a push app instead of a connection that NOIR keeps open. Until
 * the server has confirmed the phone, and whenever that ends, [NoirConnection] uses its own connection.
 */
internal class NoirPush(
    private val connection: NoirConnection,
    private val store: NoirSessionStore,
    private val providers: NoirPushProviders,
    private val scope: CoroutineScope,
) {
    private val _provider = MutableStateFlow(store.pushProvider)
    val provider: StateFlow<String?> = _provider.asStateFlow()

    private val _state = MutableStateFlow(if (store.pushReady) NoirPushState.Ready else NoirPushState.Off)
    val state: StateFlow<NoirPushState> = _state.asStateFlow()

    private val turn = Mutex()
    private var endpoint: NoirPushEndpoint? = null

    init {
        scope.launch(Dispatchers.IO) {
            connection.awaitRestored()
            combine(connection.account, connection.background, _provider) { account, on, provider ->
                account?.takeIf { on && it.saved } to provider
            }.distinctUntilChanged().collect { (account, provider) -> turn.withLock { apply(account, provider) } }
        }
    }

    fun installed(): List<NoirPushProvider> = providers.installed()

    /** Null goes back to the connection that NOIR keeps itself. */
    fun choose(provider: String?) {
        store.pushProvider = provider
        _provider.value = provider
    }

    fun retry() {
        scope.launch(Dispatchers.IO) { turn.withLock { apply(connection.account.value, _provider.value) } }
    }

    /** Registering again is harmless. It is how the phone learns that the push app is gone or has a new address. */
    private suspend fun apply(account: NoirAccount?, provider: String?) {
        if (account == null || provider == null || !connection.background.value) {
            if (store.pushReady || _state.value != NoirPushState.Off) stop(account)
            return
        }
        if (_state.value != NoirPushState.Ready) _state.value = NoirPushState.Connecting
        attempt(account) {
            if (providers.installed().none { it.id == provider }) {
                fail(NoirPushState.Reason.PROVIDER_GONE)
            } else {
                providers.register(provider, account.api.pushInfo().key)
            }
        }
    }

    private suspend fun stop(account: NoirAccount?) {
        endpoint = null
        ready(false)
        _state.value = NoirPushState.Off
        runCatching(providers::unregister).onFailure { DebugLog.w(TAG, "Could not leave the push app", it) }
        // Without an account the session has ended, and the server forgot the phone together with it.
        try {
            account?.api?.removePush()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            DebugLog.w(TAG, "NOIR still has the old push address", failure)
        }
    }

    /** The push app gave this phone an address. The server gets it, and only then push counts as working. */
    fun onEndpoint(received: NoirPushEndpoint) {
        scope.launch(Dispatchers.IO) { turn.withLock { send(received, allowHost = null) } }
    }

    /** The owner allows the push server that the page showed. */
    fun allow(host: String) {
        scope.launch(Dispatchers.IO) { turn.withLock { endpoint?.let { send(it, allowHost = host) } } }
    }

    private suspend fun send(received: NoirPushEndpoint, allowHost: String?) {
        connection.awaitRestored()
        val account = connection.account.value ?: return
        if (_provider.value == null || !connection.background.value) return
        endpoint = received
        attempt(account) {
            val reply = account.api.registerPush(received, allowHost)
            ready(reply.registered)
            _state.value = when {
                reply.registered -> NoirPushState.Ready
                reply.host != null -> NoirPushState.NeedsOwner(reply.host, reply.canAllow)
                else -> NoirPushState.Failed(NoirPushState.Reason.SERVER, reply.error)
            }
        }
    }

    private suspend fun attempt(account: NoirAccount, block: suspend () -> Unit) {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (connection.checkSession(account, failure)) return
            DebugLog.w(TAG, "Push messages could not be set up", failure)
            when {
                (failure as? NoirHttpException)?.status == 404 -> fail(NoirPushState.Reason.SERVER_TOO_OLD)
                failure is NoirHttpException -> fail(NoirPushState.Reason.SERVER, failure.message)
                // For example without VPN. What worked before goes on working.
                !store.pushReady -> fail(NoirPushState.Reason.NETWORK)
            }
        }
    }

    private fun fail(reason: NoirPushState.Reason, detail: String? = null) {
        ready(false)
        _state.value = NoirPushState.Failed(reason, detail)
    }

    private fun ready(on: Boolean) {
        store.pushReady = on
        connection.setPushReady(on)
    }

    /** The push app could not register, or it ended the registration. Returns whether push had worked before. */
    fun onLost(reason: NoirPushState.Reason): Boolean {
        val worked = store.pushReady
        if (_provider.value != null) fail(reason)
        return worked
    }

    suspend fun test(): String? {
        val account = connection.account.value ?: return ""
        return try {
            account.api.testPush()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            connection.checkSession(account, failure)
            failure.message.orEmpty()
        }
    }

    private companion object {
        const val TAG = "NoirPush"
    }
}
