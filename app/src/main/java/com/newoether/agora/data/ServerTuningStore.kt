package com.newoether.agora.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.newoether.agora.automation.isLocalAddress
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal val SERVER_TUNING = stringPreferencesKey("server_tuning")

/** Servers by the stable id of their provider. */
class ServerTuningStore(private val store: DataStore<Preferences>) {
    val servers: Flow<Map<String, ServerTuning>> = store.data.map(::read)

    suspend fun change(server: String, change: (ServerTuning) -> ServerTuning) {
        store.edit { stored ->
            val all = read(stored)
            stored[SERVER_TUNING] = json.encodeToString(all + (server to change(all[server] ?: ServerTuning())))
        }
    }

    suspend fun plan(server: String, address: String?): ServerPlan = planOf(servers.first()[server], address)

    private fun read(stored: Preferences): Map<String, ServerTuning> =
        stored[SERVER_TUNING]?.let { runCatching { json.decodeFromString<Map<String, ServerTuning>>(it) }.getOrNull() }.orEmpty()

    companion object {
        private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

        /** An address at home or in a VPN belongs to oneself. Everything else might cost something. */
        fun planOf(tuning: ServerTuning?, address: String?): ServerPlan {
            val server = tuning ?: ServerTuning()
            val on = when (server.choice) {
                ServerEngine.AUTO -> server.auto ?: (address != null && isLocalAddress(address))
                ServerEngine.STRATA, ServerEngine.LLAMA -> true
                ServerEngine.API, ServerEngine.OFF -> false
                ServerEngine.OWN -> ServerPick.STEADY in server.picks
            }
            return ServerPlan(on, server.check, server.choice, server.picks)
        }
    }
}
