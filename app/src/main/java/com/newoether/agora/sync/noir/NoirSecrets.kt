package com.newoether.agora.sync.noir

import com.newoether.agora.connectors.ConnectorEntry
import com.newoether.agora.connectors.Connectors
import com.newoether.agora.data.ApiKeyEntry
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.util.Constants
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class NoirSecretsReply(
    val revision: String,
    val entries: Map<String, String> = emptyMap(),
    /** NOIR has these but its vault is locked. */
    val locked: List<String> = emptyList(),
) {
    override fun toString() = "NoirSecretsReply(${entries.keys}, locked=$locked)"
}

@Serializable
internal data class NoirSecretsPatch(val base: String, val changes: Map<String, String>) {
    override fun toString() = "NoirSecretsPatch(${changes.keys})"
}

@Serializable
internal data class NoirSecretsResult(val refused: Map<String, String> = emptyMap())

/** One connection, with the fields in the order in which NOIR writes them. */
@Serializable
internal data class NoirSecretConnection(
    @SerialName("address") val address: String,
    @SerialName("label") val label: String? = null,
    @SerialName("secret") val secret: String,
    @SerialName("user") val user: String,
) {
    override fun toString() = "NoirSecretConnection(address=$address)"
}

/** [refused] holds what NOIR did not accept, with its reason. */
internal data class NoirSecretsState(
    val on: Boolean = false,
    val needsPassword: Boolean = false,
    val refused: Map<String, String> = emptyMap(),
    val locked: List<String> = emptyList(),
)

/** Where the phone keeps the keys. */
internal interface NoirSecretsPhone {
    suspend fun read(): Map<String, String>

    /** Saves [value]. A key that the phone had goes only if [replace] is set; otherwise it stays as an unused one. */
    suspend fun write(name: String, value: String, replace: Boolean)

    /** What the user calls it, or null if this phone cannot use it. */
    fun title(name: String): String?

    /** False for a connection to the device itself. On another device, that address leads to something else. */
    fun travels(name: String, value: String): Boolean = true
}

/**
 * Syncs API keys and connections with the account on the NOIR server, if the user turned it on for
 * that account and entered its password. Nothing is ever deleted by a sync: a key that is gone on
 * one side stays on the other. What was synced last is remembered only as a hash.
 */
internal class NoirSecrets(
    private val phone: NoirSecretsPhone,
    private val store: Connectors.Store,
) {
    @Serializable
    private data class Saved(val account: String = "", val hashes: Map<String, String> = emptyMap(), val refused: Map<String, String> = emptyMap())

    private var saved = store.read()?.let { runCatching { Json.decodeFromString<Saved>(it) }.getOrNull() } ?: Saved()
    private val _state = MutableStateFlow(NoirSecretsState())
    val state: StateFlow<NoirSecretsState> = _state.asStateFlow()

    /** Shows what applies to [account], the one that is signed in now. */
    fun show(account: String?) {
        _state.value = NoirSecretsState(on = account != null && saved.account == account)
    }

    suspend fun turnOn(api: NoirSyncApi, account: String, password: String) {
        api.allowSecrets(password)
        if (saved.account != account) save(Saved(account))
        _state.value = NoirSecretsState(on = true)
    }

    suspend fun turnOff(api: NoirSyncApi) {
        save(Saved())
        _state.value = NoirSecretsState()
        api.stopSecrets()
    }

    /** [keep] is the user's choice for keys that are different on both sides. */
    suspend fun sync(api: NoirSyncApi, account: String, keep: NoirKeep? = null): Int {
        if (saved.account != account || account.isEmpty()) return 0
        val remote = try {
            api.secrets()
        } catch (failure: NoirHttpException) {
            if (failure.confirm != "password") throw failure
            // After a new sign-in. Everything else can still sync.
            _state.update { it.copy(on = true, needsPassword = true) }
            return 0
        }
        val local = phone.read()
        val hashes = saved.hashes.toMutableMap()
        val refused = saved.refused.toMutableMap()
        val download = mutableMapOf<String, Boolean>()
        val upload = mutableMapOf<String, String>()
        val conflicts = mutableListOf<String>()
        for (name in (local.keys + remote.entries.keys).filter { phone.title(it) != null }) {
            val here = local[name]
            val there = remote.entries[name]
            if (listOfNotNull(here, there).any { !phone.travels(name, it) }) continue
            val before = saved.hashes[name]
            when {
                name in remote.locked -> Unit
                here == there -> hashes[name] = here.orEmpty().hash()
                // Deleted on one side since the last sync. That is not undone, and not repeated on the other side.
                here == null && there?.hash() == before || there == null && here?.hash() == before -> Unit
                // NOIR said no to exactly this value before.
                here != null && refused[name] == here.hash() && (there == null || there.hash() == before) -> Unit
                there == null || here != null && there.hash() == before -> upload[name] = here.orEmpty()
                here == null || here.hash() == before -> download[name] = true
                keep == NoirKeep.PHONE -> upload[name] = here
                keep == NoirKeep.NOIR -> download[name] = false
                else -> conflicts += title(name)
            }
        }
        var reasons = emptyMap<String, String>()
        if (upload.isNotEmpty()) {
            reasons = api.patchSecrets(NoirSecretsPatch(remote.revision, upload)).refused
            for ((name, value) in upload) {
                if (name in reasons) refused[name] = value.hash() else {
                    refused.remove(name)
                    hashes[name] = value.hash()
                }
            }
            save(Saved(account, hashes, refused))
        }
        for ((name, replace) in download) {
            // Someone may have edited it on the phone in the meantime.
            if (phone.read()[name] != local[name]) continue
            val value = remote.entries.getValue(name)
            phone.write(name, value, replace)
            hashes[name] = value.hash()
        }
        save(Saved(account, hashes, refused))
        _state.update { old ->
            NoirSecretsState(on = true, locked = remote.locked.map(::title),
                refused = (old.refused.filterKeys { title -> refused.keys.any { title(it) == title } }) + reasons.mapKeys { title(it.key) })
        }
        if (conflicts.isNotEmpty()) throw NoirReviewException(
            emptySet(), "${conflicts.size} API key(s) or connection(s) are different on both sides. Both versions were kept.", conflicts,
        )
        return download.size + upload.size - reasons.size
    }

    private fun title(name: String): String = phone.title(name) ?: name

    private fun save(next: Saved) {
        if (next == saved) return
        store.write(Json.encodeToString(next))
        saved = next
    }

    private fun String.hash(): String =
        MessageDigest.getInstance("SHA-256").digest(encodeToByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        val models = mapOf(
            "featherless" to Constants.PROVIDER_FEATHERLESS, "openai" to Constants.PROVIDER_OPENAI,
            "openrouter" to Constants.PROVIDER_OPEN_ROUTER, "gemini" to Constants.PROVIDER_GOOGLE,
            "anthropic" to Constants.PROVIDER_ANTHROPIC, "groq" to Constants.PROVIDER_GROQ,
            "mistral" to Constants.PROVIDER_MISTRAL, "together" to Constants.PROVIDER_TOGETHER,
            "chutes" to Constants.PROVIDER_CHUTES,
        )
        val search = mapOf("brave" to "Brave", "serper" to "Serper", "tavily" to "Tavily")

        private val CONNECTION = Regex("connect:([a-z0-9]+)(_[2-9])?")

        /** The service of a connection such as `connect:github_2`, or null if [name] is none. */
        fun service(name: String): String? = CONNECTION.matchEntire(name)?.groupValues?.get(1)

        /** The name of an API key, or null if [name] is something else. */
        fun title(name: String): String? = when (name.substringBefore(':')) {
            "model" -> models[name.substringAfter(':')]
            "search" -> search[name.substringAfter(':')]
            else -> null
        }
    }
}

/** The keys in the app's settings and connections. */
internal class NoirSecretsSettings(
    private val settings: SettingsManager,
    private val connectors: () -> Connectors,
) : NoirSecretsPhone {
    override suspend fun read(): Map<String, String> = buildMap {
        val keys = settings.apiKeys.first()
        val active = settings.activeApiKeyIds.first()
        for ((id, provider) in NoirSecrets.models) {
            current(keys, active, provider)?.key?.trim()?.takeIf { it.isNotEmpty() }?.let { put("model:$id", it) }
        }
        val search = settings.webSearchApiKeys.first()
        for (id in NoirSecrets.search.keys) search[id]?.trim()?.takeIf { it.isNotEmpty() }?.let { put("search:$id", it) }
        for ((id, entry) in connectors().entries.value) if (title("connect:$id") != null) {
            put("connect:$id", Json.encodeToString(NoirSecretConnection(
                address = entry.address.trimEnd('/'), label = entry.label.ifEmpty { null }, secret = entry.secret, user = entry.user)))
        }
    }

    /** Google and Microsoft give every device its own access, so those stay where they are. */
    override fun title(name: String): String? {
        val service = NoirSecrets.service(name) ?: return NoirSecrets.title(name)
        if (connectors().catalogue.services[service].let { it == null || it.oauth != null }) return null
        return connectors().title(name.substringAfter(':'))
    }

    override fun travels(name: String, value: String): Boolean {
        if (!name.startsWith("connect:")) return true
        val address = try { Json.decodeFromString<NoirSecretConnection>(value).address } catch (_: IllegalArgumentException) { return false }
        return address.lowercase().split(',').none { LOOPBACK.containsMatchIn(it.trim()) }
    }

    override suspend fun write(name: String, value: String, replace: Boolean) {
        val id = name.substringAfter(':')
        when (name.substringBefore(':')) {
            "model" -> {
                val provider = NoirSecrets.models.getValue(id)
                val keys = settings.apiKeys.first()
                val old = current(keys, settings.activeApiKeyIds.first(), provider)?.takeIf { replace }
                val entry = old?.copy(key = value) ?: ApiKeyEntry(name = "NOIR", key = value, provider = provider)
                settings.saveApiKeys(if (old == null) keys + entry else keys.map { if (it.id == old.id) entry else it })
                settings.setActiveApiKeyId(provider, entry.id)
                settings.providerListStore.addBuiltIn(provider)
            }
            "search" -> settings.saveWebSearchApiKey(id, value)
            "connect" -> {
                val fields = Json.decodeFromString<NoirSecretConnection>(value)
                connectors().receive(id, ConnectorEntry(service = NoirSecrets.service(name)!!,
                    address = fields.address, user = fields.user, secret = fields.secret, label = fields.label.orEmpty()))
            }
        }
    }

    private fun current(keys: List<ApiKeyEntry>, active: Map<String, String>, provider: String): ApiKeyEntry? =
        keys.filter { it.provider == provider }.let { own -> own.find { it.id == active[provider] } ?: own.firstOrNull() }

    private companion object {
        val LOOPBACK = Regex("""^([a-z]+://)?(localhost|[a-z0-9.-]+\.localhost|127\.[0-9.]+|0\.0\.0\.0|\[?::1\]?|\[::\]|\[::ffff:[^\]]*\])\.?(:\d+)?(/|$)""")
    }
}
