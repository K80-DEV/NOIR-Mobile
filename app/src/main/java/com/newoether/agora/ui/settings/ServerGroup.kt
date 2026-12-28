package com.newoether.agora.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.data.NotebookSettings
import com.newoether.agora.data.ServerCheck
import com.newoether.agora.data.ServerEngine
import com.newoether.agora.data.ServerPick
import com.newoether.agora.data.ServerPlan
import com.newoether.agora.data.ServerTuningStore
import com.newoether.agora.model.ModelId
import com.newoether.agora.viewmodel.ChatViewModel
import com.newoether.agora.viewmodel.ServerChecker
import com.newoether.agora.viewmodel.checkServer
import com.newoether.agora.viewmodel.serverId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** A server of one's own: what NOIR does for it, and a test that finds out what suits it. */
@Composable
internal fun ServerGroup(providerName: String, address: String, saved: Boolean, viewModel: ChatViewModel) {
    val store = viewModel.settings.settingsManager.servers
    val server = viewModel.settings.serverId(providerName)
    val servers by remember(store) { store.servers }.collectAsState(emptyMap())
    val enabled by viewModel.settings.enabledModels.collectAsState()
    val models = enabled.filter { ModelId.parse(it).providerName.let { name -> name == server || name == providerName } }.map { ModelId.parse(it).modelName }.distinct()
    var chosen by rememberSaveable(server) { mutableStateOf<String?>(null) }
    var step by remember(server) { mutableStateOf<ServerChecker.Step?>(null) }
    var problem by remember(server) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val model = chosen?.takeIf { it in models } ?: servers[server]?.check?.model?.takeIf { it in models } ?: models.firstOrNull()
    val failed = stringResource(R.string.server_failed)

    fun test() {
        if (step != null || model == null) return
        step = ServerChecker.Step.WAKE
        problem = null
        scope.launch {
            try {
                viewModel.checkServer(providerName, model) { step = it }
            } catch (cancelled: CancellationException) {
                if (cancelled !is kotlinx.coroutines.TimeoutCancellationException) throw cancelled
                problem = failed
            } catch (error: Exception) {
                problem = error.message?.takeIf(String::isNotBlank) ?: failed
            } finally {
                step = null
            }
        }
    }

    val plan = ServerTuningStore.planOf(servers[server], address)
    val notebook by remember(store) { viewModel.settings.settingsManager.notebook.settings }.collectAsState(NotebookSettings())
    fun choose(engine: ServerEngine) = scope.launch {
        store.change(server) {
            it.copy(
                engine = engine, auto = if (engine == ServerEngine.AUTO) null else it.auto,
                // Custom starts with what was on until now.
                picks = if (engine == ServerEngine.OWN && it.picks.isEmpty()) plan.picksNow(notebook.readAhead) else it.picks,
            )
        }
    }
    ServerRows(
        plan = plan, models = models, model = model, step = step, problem = problem, saved = saved,
        onEngine = ::choose,
        onPick = { pick, on -> scope.launch { store.change(server) { it.copy(picks = if (on) it.picks + pick else it.picks - pick) } } },
        onModel = { chosen = it }, onTest = ::test,
    )
}

@Composable
internal fun ServerRows(
    plan: ServerPlan, models: List<String>, model: String?, step: ServerChecker.Step?, problem: String?, saved: Boolean,
    onEngine: (ServerEngine) -> Unit, onPick: (ServerPick, Boolean) -> Unit, onModel: (String) -> Unit, onTest: () -> Unit,
) {
    SettingsGroup(title = stringResource(R.string.server_group), items = buildList {
        add {
            val names = ServerEngine.entries.map { it.name to it.label() }
            SpeechDropdownItem(
                title = stringResource(R.string.server_engine), description = stringResource(plan.about), icon = Icons.Rounded.AutoAwesome,
                selectedLabel = plan.engine.label(), options = names, selectedKey = plan.engine.name, onSelect = { onEngine(ServerEngine.valueOf(it)) },
            )
        }
        if (plan.engine == ServerEngine.OWN) ServerPick.entries.forEach { pick ->
            add { SwitchRow(pick.title, pick.about, Icons.Rounded.Tune, pick in plan.picks) { onPick(pick, it) } }
        }
        if (models.size > 1) add {
            SpeechDropdownItem(
                title = stringResource(R.string.server_model), description = stringResource(R.string.server_model_desc), icon = Icons.Rounded.Memory,
                selectedLabel = model.orEmpty(), options = models.map { it to it }, selectedKey = model.orEmpty(), onSelect = onModel,
            )
        }
        add {
            val ready = saved && model != null && step == null
            SettingsItem(
                headlineContent = { Text(stringResource(R.string.server_test)) },
                supportingContent = {
                    Text(
                        when {
                            step != null -> stringResource(step.label)
                            problem != null -> problem
                            !saved -> stringResource(R.string.server_save_first)
                            model == null -> stringResource(R.string.server_no_model)
                            else -> stringResource(R.string.server_test_desc)
                        },
                        color = if (problem != null && step == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                leadingContent = { Icon(Icons.Rounded.Speed, null, tint = MaterialTheme.colorScheme.primary) },
                trailingContent = if (step == null) null else ({ CircularProgressIndicator() }),
                modifier = if (ready) Modifier.clickable(onClick = onTest) else Modifier,
            )
        }
        plan.check?.let { check ->
            add {
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.server_result, check.model)) },
                    supportingContent = {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { serverFindings(check, plan.on, plan.engine).forEach { Text(it) } }
                    },
                    leadingContent = { Icon(Icons.Rounded.Checklist, null, tint = MaterialTheme.colorScheme.primary) },
                )
            }
        }
    })
}

private val ServerChecker.Step.label
    get() = when (this) {
        ServerChecker.Step.WAKE -> R.string.server_step_wake
        ServerChecker.Step.READ -> R.string.server_step_read
        ServerChecker.Step.AGAIN -> R.string.server_step_again
        ServerChecker.Step.REASON -> R.string.server_step_reason
        ServerChecker.Step.OTHER -> R.string.server_step_other
        ServerChecker.Step.TOGETHER -> R.string.server_step_together
    }

@Composable
private fun ServerEngine.label() = when (this) {
    ServerEngine.AUTO -> stringResource(R.string.server_engine_auto)
    ServerEngine.STRATA -> "Strata"
    ServerEngine.LLAMA -> "llama.cpp"
    ServerEngine.API -> stringResource(R.string.server_engine_api)
    ServerEngine.OWN -> stringResource(R.string.server_engine_own)
    ServerEngine.OFF -> stringResource(R.string.server_engine_off)
}

private val ServerPlan.about
    get() = when (engine) {
        ServerEngine.AUTO -> if (on) R.string.server_auto_home else R.string.server_auto_paid
        ServerEngine.STRATA -> R.string.server_strata_desc
        ServerEngine.LLAMA -> R.string.server_llama_desc
        ServerEngine.API -> R.string.server_api_desc
        ServerEngine.OWN -> R.string.server_own_desc
        ServerEngine.OFF -> R.string.server_off_desc
    }

private val ServerPick.title
    get() = when (this) {
        ServerPick.STEADY -> R.string.server_steady
        ServerPick.THINKING -> R.string.server_back
        ServerPick.AHEAD -> R.string.server_ahead
        ServerPick.WAIT -> R.string.server_wait
        ServerPick.SIDE -> R.string.server_side
    }

private val ServerPick.about
    get() = when (this) {
        ServerPick.STEADY -> R.string.server_steady_desc
        ServerPick.THINKING -> R.string.server_back_desc
        ServerPick.AHEAD -> R.string.server_ahead_desc
        ServerPick.WAIT -> R.string.server_wait_desc
        ServerPick.SIDE -> R.string.server_side_desc
    }

/** The result in plain sentences: what was found, and what NOIR does because of it. */
@Composable
internal fun serverFindings(check: ServerCheck, on: Boolean, engine: ServerEngine = ServerEngine.AUTO): List<String> = buildList {
    check.engine?.let { add(stringResource(R.string.server_is, it.label())) }
    fun seconds(ms: Long) = if (ms < 10_000) "%.1f".format(ms / 1000.0) else (ms / 1000).toString()
    add(stringResource(R.string.server_speed, check.readsPerSecond, check.writesPerSecond?.let { if (it < 10) "%.1f".format(it) else it.roundToInt().toString() } ?: "?"))
    val times = seconds(check.firstMs) to seconds(check.nextMs)
    add(
        when {
            check.keeps -> stringResource(R.string.server_keeps, times.first, times.second)
            check.keepsWithThinking -> stringResource(if (on) R.string.server_thinking_on else R.string.server_thinking)
            check.keepsWithoutTools -> stringResource(R.string.server_tools)
            check.keepsSometimes -> stringResource(R.string.server_sometimes)
            else -> stringResource(R.string.server_forgets, times.first, times.second)
        },
    )
    if ((check.keeps || check.keepsWithThinking) && !check.keepsAfterOther) add(stringResource(R.string.server_other))
    if (!on && engine == ServerEngine.AUTO) add(stringResource(R.string.server_switch_on))
    add(stringResource(if (check.together) R.string.server_together else if (on) R.string.server_single_on else R.string.server_single))
}
