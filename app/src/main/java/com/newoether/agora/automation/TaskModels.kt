package com.newoether.agora.automation

import com.newoether.agora.data.TaskBackupStore
import com.newoether.agora.data.decodeModelList
import com.newoether.agora.data.local.TaskEntity
import com.newoether.agora.data.repository.SettingsRepository
import com.newoether.agora.util.Constants
import com.newoether.agora.viewmodel.ProviderRegistry
import kotlinx.coroutines.flow.first

/** The models that may work on a task on this phone, in the order in which they are tried. */
class TaskModels(
    private val backups: TaskBackupStore,
    private val settings: SettingsRepository,
    private val providers: ProviderRegistry,
) {
    suspend fun order(task: TaskEntity): List<String?> {
        settings.awaitInitialLoad()
        providers.awaitInitialSync()
        val main = task.modelId ?: settings.selectedModel.value
        val listed = task.backupModels?.let(::decodeModelList) ?: backups.models.first()
        val mayLeave = !isLocal(main) || backups.cloudAllowed.first()
        return listOf(task.modelId) + listed.filter { it != main && (mayLeave || isLocal(it)) }
    }

    /** True when a listed cloud model would take over from a local one. The user has to agree to that once. */
    suspend fun needsConsent(main: String?, listed: List<String>): Boolean =
        !backups.cloudAllowed.first() && isLocal(main ?: settings.selectedModel.value) && listed.any { !isLocal(it) }

    private fun isLocal(model: String): Boolean = providers.isLocalModel(model)
}

/** True when the model runs on this phone, in the home network or in a VPN. */
internal fun ProviderRegistry.isLocalModel(model: String): Boolean {
    val provider = providerForModel(model)
    return provider == Constants.PROVIDER_LOCAL || isLocalAddress(getEffectiveBaseUrl(provider))
}

/** True for this device, a home network or a VPN. Names count as local only when they cannot be on the internet. */
internal fun isLocalAddress(url: String?): Boolean {
    val host = url?.let { runCatching { java.net.URI(it.trim()).host }.getOrNull() }?.lowercase()?.trim('[', ']') ?: return false
    if (host == "localhost" || ('.' !in host && ':' !in host)) return true
    if (LOCAL_NAMES.any(host::endsWith)) return true
    if (':' in host) return host == "::1" || host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe80")
    val parts = host.split('.').map { it.toIntOrNull() ?: return false }
    if (parts.size != 4) return false
    return when (parts[0]) {
        10, 127 -> true
        172 -> parts[1] in 16..31
        192 -> parts[1] == 168
        169 -> parts[1] == 254
        100 -> parts[1] in 64..127
        else -> false
    }
}

private val LOCAL_NAMES = listOf(".local", ".lan", ".home.arpa", ".internal", ".ts.net")
