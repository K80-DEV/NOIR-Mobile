package com.newoether.agora.connectors

import java.io.IOException
import kotlinx.serialization.Serializable

/**
 * What the user entered for one service. [user] is the account name, API key or client ID and
 * [secret] the token or password; the catalogue says which. [certificate] is set if the user
 * confirmed a certificate by hand.
 */
@Serializable
internal data class ConnectorEntry(
    /** The id in the catalogue. Empty in entries of older versions, where the key says it. */
    val service: String = "",
    val address: String = "",
    val user: String = "",
    val secret: String = "",
    val refresh: String = "",
    val certificate: String = "",
    /** Whom or what NOIR found there, for the settings page. */
    val account: String = "",
    /** The user's own name for it, if there are several of one kind. */
    val label: String = "",
    val enabled: Boolean = true,
    val permissions: ConnectorPermissions = ConnectorPermissions(),
    /** What Google or Microsoft were asked for: "read", "full" or "work". */
    val scope: String = "read",
) {
    override fun toString() = "ConnectorEntry(service=$service, address=$address, account=$account, enabled=$enabled)"
}

/** [message] is for the model and in English. The settings page words [kind] itself. */
internal class ConnectorException(val kind: Kind, message: String) : IOException(message) {
    enum class Kind { ADDRESS, REFUSED, UNREACHABLE, OTHER }
}
