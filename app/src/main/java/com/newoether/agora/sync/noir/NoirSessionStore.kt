package com.newoether.agora.sync.noir

import android.content.Context
import androidx.core.content.edit
import com.newoether.agora.util.SecretCrypto
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Base64

/** Where to sign in. Nothing here is secret. [certificate] is empty if Android trusts the server by itself. */
@Serializable
internal data class NoirServer(val address: String, val certificate: String, val username: String) {
    fun certificateBytes(): ByteArray? = certificate.takeIf { it.isNotEmpty() }?.let(Base64.getDecoder()::decode)

    companion object {
        fun of(address: String, certificate: ByteArray?, username: String) =
            NoirServer(address, certificate?.let(Base64.getEncoder()::encodeToString).orEmpty(), username)
    }
}

@Serializable
internal data class NoirSavedSession(val server: NoirServer, val account: String, val token: String)

/** Keeps the NOIR session across app restarts, encrypted with a key that cannot leave the phone. */
internal class NoirSessionStore(
    context: Context,
    private val seal: (String) -> String? = { SecretCrypto.encrypt(it).takeIf(SecretCrypto::isEncrypted) },
    private val open: (String) -> String = SecretCrypto::decrypt,
) {
    private val preferences = context.getSharedPreferences("noir_session", Context.MODE_PRIVATE)

    val session: NoirSavedSession?
        get() = preferences.getString("session", null)?.let(open)?.let {
            runCatching { Json.decodeFromString<NoirSavedSession>(it) }.getOrNull()
        }

    val lastServer: NoirServer?
        get() = preferences.getString("server", null)?.let {
            runCatching { Json.decodeFromString<NoirServer>(it) }.getOrNull()
        }

    /** Returns false if the phone cannot encrypt the session. It is then not saved at all. */
    fun save(session: NoirSavedSession, staySignedIn: Boolean): Boolean {
        val sealed = if (staySignedIn) seal(Json.encodeToString(session)) else null
        preferences.edit(commit = true) {
            putString("server", Json.encodeToString(session.server))
            if (sealed == null) remove("session") else putString("session", sealed)
        }
        return sealed != null
    }

    /** Ends the saved session. The server stays filled in for the next sign-in. */
    fun forgetSession() = preferences.edit(commit = true) { remove("session") }

    var backgroundApprovals: Boolean
        get() = preferences.getBoolean("background_approvals", false)
        set(value) = preferences.edit { putBoolean("background_approvals", value) }

    /** The app that delivers push messages, or null for the connection that NOIR keeps itself. */
    var pushProvider: String?
        get() = preferences.getString("push_provider", null)
        set(value) = preferences.edit { putString("push_provider", value) }

    /** Whether the server confirmed that it reaches this phone through [pushProvider]. */
    var pushReady: Boolean
        get() = preferences.getBoolean("push_ready", false)
        set(value) = preferences.edit { putBoolean("push_ready", value) }

    var autoSync: Boolean
        get() = preferences.getBoolean("auto_sync", false)
        set(value) = preferences.edit { putBoolean("auto_sync", value) }
}
