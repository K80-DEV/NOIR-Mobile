package com.newoether.agora.connectors

import android.content.Context
import android.os.SystemClock
import com.newoether.agora.R
import com.newoether.agora.auth.OAuthCredentialFile
import com.newoether.agora.auth.openInBrowser
import com.newoether.agora.connectors.ConnectorException.Kind
import com.newoether.agora.sync.noir.NoirCertificate
import com.newoether.agora.sync.noir.NoirSyncApi
import com.newoether.agora.util.DebugLog
import java.io.IOException
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** What the settings page shows while the user connects one service. */
internal data class ConnectorStatus(
    val busy: Boolean = false,
    /** To enter on Microsoft's page. */
    val code: String? = null,
    /** Android does not trust this certificate. The user decides. */
    val certificate: NoirCertificate? = null,
    val failure: Kind? = null,
    val detail: String = "",
)

/**
 * The user's connections. The tokens are encrypted with a key that cannot leave the phone, are in
 * no backup or export, and never reach the model or a message on screen.
 */
internal class Connectors(
    context: Context,
    private val scope: CoroutineScope,
    private val http: ConnectorHttp = ConnectorHttp(),
    private val signIn: ConnectorSignIn = ConnectorSignIn(http, { openInBrowser(context.applicationContext, it) }),
    private val store: Store = FileStore(context.applicationContext),
    private val certificateOf: suspend (String) -> NoirCertificate = { NoirSyncApi.certificateOf(it) },
    private val now: () -> Long = SystemClock::elapsedRealtime,
    checks: (Connectors) -> ConnectorTools = { ConnectorTools(it, http) },
) {
    interface Store {
        fun read(): String?
        fun write(text: String)
    }

    /** Refuses to save at all if the phone cannot encrypt. */
    class FileStore(context: Context, name: String = "connections") : Store {
        private val file = OAuthCredentialFile(context, name, requireEncryption = true)
        override fun read() = file.read()
        override fun write(text: String) = file.write(text)
    }

    private val appContext = context.applicationContext
    private val json = Json { ignoreUnknownKeys = true }
    private val _entries = MutableStateFlow(load())
    val entries: StateFlow<Map<Connector, ConnectorEntry>> = _entries.asStateFlow()
    private val _status = MutableStateFlow<Map<Connector, ConnectorStatus>>(emptyMap())
    val status: StateFlow<Map<Connector, ConnectorStatus>> = _status.asStateFlow()
    val tools = checks(this)

    private val jobs = ConcurrentHashMap<Connector, Job>()
    private val access = ConcurrentHashMap<Connector, Access>()
    private val renewing = Connector.entries.associateWith { Mutex() }

    private class Access(val token: String, val refresh: String, val until: Long)

    /** Only connections that the user left switched on. */
    fun active(connector: Connector): ConnectorEntry? = _entries.value[connector]?.takeIf { it.enabled }

    /**
     * Tries [draft] and saves it if it works. An empty secret means the saved one. With an address
     * whose certificate Android does not trust, it asks first: nothing secret is sent before that.
     */
    fun connect(connector: Connector, draft: ConnectorEntry, accepted: NoirCertificate? = null) = start(connector) {
        val old = _entries.value[connector]
        var entry = draft.copy(
            address = draft.address.trim(), user = draft.user.trim(),
            secret = draft.secret.trim().ifEmpty { old?.secret.orEmpty() },
            refresh = "", certificate = "", account = "", enabled = true,
        )
        if (connector.needsAddress) {
            val url = ConnectorHttp.address(entry.address)
            entry = entry.copy(address = url.toString())
            if (url.isHttps) {
                val seen = try {
                    certificateOf(entry.address)
                } catch (failure: IOException) {
                    throw ConnectorException(Kind.UNREACHABLE, failure.javaClass.simpleName)
                }
                val encoded = Base64.getEncoder().encodeToString(seen.encoded)
                if (!seen.trusted) {
                    val known = accepted?.encoded?.contentEquals(seen.encoded) == true ||
                        old?.address == entry.address && old.certificate == encoded
                    if (!known) {
                        _status.update { it + (connector to ConnectorStatus(certificate = seen)) }
                        return@start
                    }
                    entry = entry.copy(certificate = encoded)
                }
            }
        }
        val first = when (connector) {
            Connector.GOOGLE -> signIn.google(entry, appContext.getString(R.string.connector_browser_done), appContext.getString(R.string.connector_browser_back))
            Connector.MICROSOFT -> signIn.microsoft(entry) { code ->
                _status.update { it + (connector to ConnectorStatus(busy = true, code = code)) }
            }
            else -> null
        }
        if (first != null) entry = entry.copy(refresh = first.refresh.orEmpty())
        val account = tools.check(connector, entry, first?.access)
        withContext(NonCancellable) {
            change(connector) { entry.copy(account = account) }
            if (first != null) remember(connector, entry.refresh, first) else access.remove(connector)
        }
        _status.update { it - connector }
    }

    /** Forgets the connection, and tells Google that the access is over. */
    fun disconnect(connector: Connector) {
        cancel(connector)
        val old = _entries.value[connector] ?: return
        access.remove(connector)
        scope.launch(Dispatchers.IO) {
            change(connector) { null }
            try {
                signIn.revoke(connector, old)
            } catch (failure: ConnectorException) {
                DebugLog.w(TAG, "The access could not be ended at the service: ${failure.message}")
            }
        }
    }

    /**
     * Saves a connection that came from the user's NOIR server, which has already used it. If Android does
     * not trust its certificate, the tools say so until the user connects it once on the settings page.
     */
    fun receive(connector: Connector, entry: ConnectorEntry) {
        if (connector.needsAddress) ConnectorHttp.address(entry.address)
        access.remove(connector)
        change(connector) { old ->
            entry.copy(
                enabled = old?.enabled ?: true,
                certificate = old?.certificate.orEmpty().takeIf { old?.address?.trimEnd('/') == entry.address.trimEnd('/') }.orEmpty(),
                account = old?.account.orEmpty().takeIf { old?.secret == entry.secret }.orEmpty(),
            )
        }
    }

    fun setEnabled(connector: Connector, on: Boolean) {
        scope.launch(Dispatchers.IO) { change(connector) { it?.copy(enabled = on) } }
    }

    /** Stops a sign-in that is waiting for the browser, or puts a question aside. */
    fun cancel(connector: Connector) {
        jobs.remove(connector)?.cancel()
        _status.update { it - connector }
    }

    /** A current token for Google or Microsoft. */
    suspend fun token(connector: Connector): String = renewing.getValue(connector).withLock {
        val entry = _entries.value[connector] ?: throw ConnectorException(Kind.REFUSED, "Error: ${connector.title} is not connected.")
        access[connector]?.takeIf { it.refresh == entry.refresh && it.until > now() }?.let { return@withLock it.token }
        // A new token may replace the old one for good, so it must be saved even if the chat stops.
        withContext(NonCancellable) {
            val fresh = signIn.refresh(connector, entry)
            val refresh = fresh.refresh ?: entry.refresh
            if (refresh != entry.refresh) change(connector) { if (it?.refresh == entry.refresh) it.copy(refresh = refresh) else it }
            remember(connector, refresh, fresh)
            fresh.access
        }
    }

    fun forgetToken(connector: Connector) { access.remove(connector) }

    private fun remember(connector: Connector, refresh: String, tokens: ConnectorTokens) {
        access[connector] = Access(tokens.access, refresh, now() + (tokens.lifetime - 60).coerceAtLeast(0) * 1000)
    }

    private fun start(connector: Connector, work: suspend () -> Unit) {
        jobs.remove(connector)?.cancel()
        _status.update { it + (connector to ConnectorStatus(busy = true)) }
        jobs[connector] = scope.launch(Dispatchers.IO) {
            fun failed(kind: Kind, detail: String) =
                _status.update { it + (connector to ConnectorStatus(failure = kind, detail = detail)) }
            try {
                work()
            } catch (_: TimeoutCancellationException) {
                failed(Kind.OTHER, "timeout")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (known: ConnectorException) {
                failed(known.kind, known.message.orEmpty().removePrefix("Error: "))
            } catch (failure: Exception) {
                DebugLog.w(TAG, "${connector.title} could not be connected: ${failure.javaClass.simpleName}")
                failed(Kind.OTHER, failure.message ?: failure.javaClass.simpleName)
            }
        }
    }

    @Synchronized
    private fun change(connector: Connector, edit: (ConnectorEntry?) -> ConnectorEntry?) {
        val next = edit(_entries.value[connector])
        val all = if (next == null) _entries.value - connector else _entries.value + (connector to next)
        store.write(json.encodeToString(all.mapKeys { it.key.name }))
        _entries.value = all
    }

    private fun load(): Map<Connector, ConnectorEntry> {
        val saved = store.read() ?: return emptyMap()
        val entries = runCatching { json.decodeFromString<Map<String, ConnectorEntry>>(saved) }.getOrDefault(emptyMap())
        return entries.mapNotNull { (name, entry) -> Connector.entries.find { it.name == name }?.to(entry) }.toMap()
    }

    private companion object {
        const val TAG = "Connectors"
    }
}
