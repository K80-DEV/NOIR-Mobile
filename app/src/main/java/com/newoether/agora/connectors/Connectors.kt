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
import java.time.ZoneId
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
    private val android: Context = context.applicationContext,
    val catalogue: ConnectorCatalogue = ConnectorCatalogue { name ->
        android.assets.open("connectors/$name").use { it.readBytes().decodeToString() }
    },
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val mailServers: MailLookup = MailLookup(http),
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

    private val json = Json { ignoreUnknownKeys = true }
    private val _entries = MutableStateFlow(load())
    val entries: StateFlow<Map<String, ConnectorEntry>> = _entries.asStateFlow()
    private val _status = MutableStateFlow<Map<String, ConnectorStatus>>(emptyMap())
    val status: StateFlow<Map<String, ConnectorStatus>> = _status.asStateFlow()

    private val jobs = ConcurrentHashMap<String, Job>()
    private val access = ConcurrentHashMap<String, Access>()
    private val renewing = ConcurrentHashMap<String, Mutex>()
    private val sessions = ConcurrentHashMap<String, Pair<ConnectorEntry, ConnectorSession>>()

    private class Access(val token: String, val refresh: String, val until: Long)

    /** Only connections that the user left switched on. */
    fun active(id: String): ConnectorEntry? = _entries.value[id]?.takeIf { it.enabled }

    /** A name for another connection of [service], or null if there cannot be one. */
    fun freeId(service: String): String? {
        val taken = _entries.value.keys
        if (service !in taken) return service
        if (service in ONLY_ONE) return null
        return (2..9).map { "${service}_$it" }.firstOrNull { it !in taken }
    }

    fun title(id: String): String {
        val entry = _entries.value[id]
        val title = catalogue.services[entry?.service ?: id.substringBefore('_')]?.title ?: id
        return entry?.label?.takeIf { it.isNotBlank() }?.let { "$title ($it)" } ?: title
    }

    /**
     * The registration to sign in with if the user enters none: first what they entered for another
     * connection of the same company, then the one that came with NOIR.
     */
    fun registration(company: String, except: String = ""): Pair<String, String>? =
        _entries.value.entries.firstOrNull { (id, entry) -> id != except && entry.user.isNotEmpty() && catalogue.services[entry.service]?.oauth == company }
            ?.let { it.value.user to it.value.secret } ?: catalogue.registration(company)

    fun service(entry: ConnectorEntry): ConnectorService = catalogue.service(entry.service)

    /**
     * Tries [draft] and saves it if it works, or without that if the user wants it [anyway]. An empty
     * secret means the saved one, but only for the same address. With an address whose certificate
     * Android does not trust, it asks first: nothing secret is sent before that.
     */
    fun connect(id: String, draft: ConnectorEntry, accepted: NoirCertificate? = null, anyway: Boolean = false) = start(id) {
        val old = _entries.value[id]
        val service = draft.service.ifEmpty { old?.service ?: id }
        val about = catalogue.services[service] ?: throw ConnectorException(Kind.OTHER, "NOIR does not know this service.")
        var entry = draft.copy(
            service = service, address = draft.address.trim(), user = draft.user.trim(), secret = draft.secret.trim(), label = draft.label.trim(),
            refresh = "", certificate = "", account = "", enabled = old?.enabled ?: true, permissions = old?.permissions ?: draft.permissions,
        )
        if (about.mail && entry.address.isEmpty()) entry = entry.copy(address = mailServers.find(entry.user, catalogue.mail).toString())
        if (about.address != null) {
            entry = entry.copy(address = if (about.mail) MailServers.of(entry.address).toString() else ConnectorHttp.address(entry.address).toString().trimEnd('/'))
            val same = old != null && old.address.trimEnd('/') == entry.address
            if (about.mail || entry.address.startsWith("https://")) {
                val seen = try {
                    if (about.mail) MailLine.certificate(MailServers.of(entry.address)) else certificateOf(entry.address)
                } catch (failure: IOException) {
                    if (!anyway) throw failure as? ConnectorException ?: ConnectorException(Kind.UNREACHABLE, failure.javaClass.simpleName)
                    null
                }
                val encoded = seen?.let { Base64.getEncoder().encodeToString(it.encoded) }.orEmpty()
                if (seen == null) entry = entry.copy(certificate = old?.certificate.orEmpty().takeIf { same }.orEmpty())
                else if (!seen.trusted) {
                    val known = accepted?.encoded?.contentEquals(seen.encoded) == true || same && old?.certificate == encoded
                    if (!known) {
                        _status.update { it + (id to ConnectorStatus(certificate = seen)) }
                        return@start
                    }
                    entry = entry.copy(certificate = encoded)
                }
            }
            if (entry.secret.isEmpty() && !old?.secret.isNullOrEmpty() && !same) {
                // Whoever holds the phone for a moment must not be able to send the saved key elsewhere.
                throw ConnectorException(Kind.ADDRESS, "Enter ${about.secret} again, because the address changed.")
            }
        }
        if (entry.secret.isEmpty()) entry = entry.copy(secret = old?.secret.orEmpty())
        if (about.oauth != null && entry.user.isEmpty()) {
            // Kept with the connection, because its access belongs to this registration.
            val known = registration(about.oauth, id) ?: throw ConnectorException(Kind.OTHER, "${about.user} is missing.")
            entry = entry.copy(user = known.first, secret = known.second)
        }
        val first = when (about.oauth) {
            "google" -> signIn.google(entry, android.getString(R.string.connector_browser_done), android.getString(R.string.connector_browser_back))
            "microsoft" -> signIn.microsoft(entry) { code ->
                _status.update { it + (id to ConnectorStatus(busy = true, code = code)) }
            }
            else -> null
        }
        if (first != null) entry = entry.copy(refresh = first.refresh.orEmpty())
        val account = try {
            runner(entry, first?.access ?: entry.secret, ConnectorSession()).check()
        } catch (refused: ConnectorException) {
            // After a sign-in the user may have allowed the calendar but not the mail. Then there is no name to show.
            if (!anyway && (first == null || refused.kind != Kind.REFUSED)) throw refused
            ""
        }
        withContext(NonCancellable) {
            change(id) { entry.copy(account = account) }
            if (first != null) remember(id, entry.refresh, first) else access.remove(id)
        }
        _status.update { it - id }
    }

    /** Runs one allowed action and returns the answer for the model. */
    suspend fun run(id: String, call: ConnectorCall, fields: String?): String {
        val entry = active(id) ?: throw ConnectorException(Kind.REFUSED, "Error: ${title(id)} is not connected.")
        val signsIn = catalogue.services[entry.service]?.oauth != null
        // A changed key or address needs a new login.
        val made = entry.copy(permissions = ConnectorPermissions(), refresh = "", label = "", account = "")
        val session = sessions.compute(id) { _, known -> known?.takeIf { it.first == made } ?: (made to ConnectorSession()) }!!.second
        return try {
            runner(entry, if (signsIn) token(id) else entry.secret, session).run(call, fields)
        } catch (refused: ConnectorException) {
            if (signsIn && refused.kind == Kind.REFUSED) access.remove(id)
            throw refused
        }
    }

    private fun runner(entry: ConnectorEntry, secret: String, session: ConnectorSession): ConnectorRunner {
        val service = service(entry)
        return ConnectorRunner(service, entry.address, if (service.data["oauth"] == null) entry.user else "", secret,
            ConnectorConnection(service, entry, secret, http, zone()), session, zone())
    }

    fun permit(id: String, permissions: ConnectorPermissions) {
        scope.launch(Dispatchers.IO) { change(id) { it?.copy(permissions = permissions) } }
    }

    /** Forgets the connection, and tells Google that the access is over. */
    fun disconnect(id: String) {
        cancel(id)
        val old = _entries.value[id] ?: return
        access.remove(id)
        scope.launch(Dispatchers.IO) {
            change(id) { null }
            try {
                signIn.revoke(old)
            } catch (failure: ConnectorException) {
                DebugLog.w(TAG, "The access could not be ended at the service: ${failure.message}")
            }
        }
    }

    /**
     * Saves a connection that came from the user's NOIR server, which has already used it. If Android does
     * not trust its certificate, the tools say so until the user connects it once on the settings page.
     */
    fun receive(id: String, entry: ConnectorEntry) {
        val about = catalogue.services.getValue(entry.service)
        if (about.address != null && !about.mail) ConnectorHttp.address(entry.address)
        access.remove(id)
        change(id) { old ->
            entry.copy(
                enabled = old?.enabled ?: true,
                certificate = old?.certificate.orEmpty().takeIf { old?.address?.trimEnd('/') == entry.address.trimEnd('/') }.orEmpty(),
                account = old?.account.orEmpty().takeIf { old?.secret == entry.secret }.orEmpty(),
                // What may be done here is decided here.
                permissions = old?.permissions ?: ConnectorPermissions(),
            )
        }
    }

    fun setEnabled(id: String, on: Boolean) {
        scope.launch(Dispatchers.IO) { change(id) { it?.copy(enabled = on) } }
    }

    /** Stops a sign-in that is waiting for the browser, or puts a question aside. */
    fun cancel(id: String) {
        jobs.remove(id)?.cancel()
        _status.update { it - id }
    }

    /** A current token for Google or Microsoft. */
    suspend fun token(id: String): String = renewing.getOrPut(id) { Mutex() }.withLock {
        val entry = _entries.value[id] ?: throw ConnectorException(Kind.REFUSED, "Error: ${title(id)} is not connected.")
        access[id]?.takeIf { it.refresh == entry.refresh && it.until > now() }?.let { return@withLock it.token }
        // A new token may replace the old one for good, so it must be saved even if the chat stops.
        withContext(NonCancellable) {
            val fresh = signIn.refresh(entry)
            val refresh = fresh.refresh ?: entry.refresh
            if (refresh != entry.refresh) change(id) { if (it?.refresh == entry.refresh) it.copy(refresh = refresh) else it }
            remember(id, refresh, fresh)
            fresh.access
        }
    }

    private fun remember(id: String, refresh: String, tokens: ConnectorTokens) {
        access[id] = Access(tokens.access, refresh, now() + (tokens.lifetime - 60).coerceAtLeast(0) * 1000)
    }

    private fun start(id: String, work: suspend () -> Unit) {
        jobs.remove(id)?.cancel()
        _status.update { it + (id to ConnectorStatus(busy = true)) }
        jobs[id] = scope.launch(Dispatchers.IO) {
            fun failed(kind: Kind, detail: String) =
                _status.update { it + (id to ConnectorStatus(failure = kind, detail = detail)) }
            try {
                work()
            } catch (_: TimeoutCancellationException) {
                failed(Kind.OTHER, "timeout")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (known: ConnectorException) {
                failed(known.kind, known.message.orEmpty().removePrefix("Error: "))
            } catch (failure: Exception) {
                DebugLog.w(TAG, "${title(id)} could not be connected: ${failure.javaClass.simpleName}")
                failed(Kind.OTHER, failure.message ?: failure.javaClass.simpleName)
            }
        }
    }

    @Synchronized
    private fun change(id: String, edit: (ConnectorEntry?) -> ConnectorEntry?) {
        val next = edit(_entries.value[id])
        val all = if (next == null) _entries.value - id else _entries.value + (id to next)
        store.write(json.encodeToString(all))
        _entries.value = all
    }

    private fun load(): Map<String, ConnectorEntry> {
        val saved = store.read() ?: return emptyMap()
        val entries = runCatching { json.decodeFromString<Map<String, ConnectorEntry>>(saved) }.getOrDefault(emptyMap())
        return entries.entries.associate { (name, entry) ->
            val id = OLD_NAMES[name] ?: name
            id to if (entry.service.isEmpty()) entry.copy(service = id) else entry
        }
    }

    private companion object {
        const val TAG = "Connectors"
        val ONLY_ONE = setOf("google", "microsoft")

        /** How versions up to 0.6.1 called them. */
        val OLD_NAMES = mapOf("GITHUB" to "github", "GOOGLE" to "google", "MICROSOFT" to "microsoft",
            "HOME_ASSISTANT" to "homeassistant", "NEXTCLOUD" to "nextcloud", "OPNSENSE" to "opnsense")
    }
}
