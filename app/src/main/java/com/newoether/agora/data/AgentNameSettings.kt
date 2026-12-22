package com.newoether.agora.data

import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

internal const val AGENT_NAME_MAX = 40

/** The name that notifications use, or null for the app's own. The user's choice wins over NOIR's. */
internal object AgentName {
    @Volatile
    var current: String? = null
}

/** What the user typed. Empty means that the name from the NOIR server is used. */
internal val SettingsManager.agentName: Flow<String>
    get() = context.dataStore.data.map { it[AGENT_NAME].orEmpty() }

/** The agent's name on the NOIR server this phone last signed in to. */
internal val SettingsManager.serverAgentName: Flow<String>
    get() = context.dataStore.data.map { it[SERVER_AGENT_NAME].orEmpty() }

internal val SettingsManager.shownAgentName: Flow<String?>
    get() = combine(agentName, serverAgentName) { own, server -> own.ifEmpty { server }.ifEmpty { null } }

internal suspend fun SettingsManager.saveAgentName(name: String) {
    context.dataStore.edit { it[AGENT_NAME] = cleanAgentName(name) }
}

internal suspend fun SettingsManager.saveServerAgentName(name: String) {
    context.dataStore.edit { it[SERVER_AGENT_NAME] = cleanAgentName(name) }
}

private fun cleanAgentName(name: String): String =
    name.filterNot(Char::isISOControl).trim().take(AGENT_NAME_MAX).trim()
