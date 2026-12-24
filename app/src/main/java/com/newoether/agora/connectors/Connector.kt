package com.newoether.agora.connectors

import java.io.IOException
import kotlinx.serialization.Serializable

/** The services the assistant can read from, the same as on the NOIR server. None of the tools change anything. */
internal enum class Connector(val title: String, val needsAddress: Boolean = false, val signsIn: Boolean = false) {
    GITHUB("GitHub"),
    GOOGLE("Google", signsIn = true),
    MICROSOFT("Microsoft 365", signsIn = true),
    HOME_ASSISTANT("Home Assistant", needsAddress = true),
    NEXTCLOUD("Nextcloud", needsAddress = true),
    OPNSENSE("OPNsense", needsAddress = true),
}

/**
 * What the user entered for one service. [user] is the account name for Nextcloud, the API key for
 * OPNsense and the client ID for Google and Microsoft. [secret] is the token, app password, API
 * secret or client secret. [certificate] is set if the user confirmed a certificate by hand.
 */
@Serializable
internal data class ConnectorEntry(
    val address: String = "",
    val user: String = "",
    val secret: String = "",
    val refresh: String = "",
    val certificate: String = "",
    /** Whom or what NOIR found there, for the settings page. */
    val account: String = "",
    val enabled: Boolean = true,
) {
    override fun toString() = "ConnectorEntry(address=$address, account=$account, enabled=$enabled)"
}

/** [message] is for the model and in English. The settings page words [kind] itself. */
internal class ConnectorException(val kind: Kind, message: String) : IOException(message) {
    enum class Kind { ADDRESS, REFUSED, UNREACHABLE, OTHER }
}
