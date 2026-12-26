package com.newoether.agora.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.data.parseTokens
import com.newoether.agora.model.ContextBudget
import com.newoether.agora.viewmodel.ChatViewModel
import kotlinx.coroutines.launch

private val COMMON = listOf(131_072, 262_144, 524_288, 1_048_576)

/** What single models, or all models of a provider, can read at once. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ContextLimitsGroup(viewModel: ChatViewModel) {
    val limits by viewModel.settings.contextLimits.collectAsState()
    val enabled by viewModel.settings.enabledModels.collectAsState()
    val names = rememberRuleNames(viewModel)
    val scope = rememberCoroutineScope()
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    val choices = names.choices(enabled, limits.keys)
    SettingsGroup(title = stringResource(R.string.model_limits), items = buildList {
        choices.filter { it in limits }.forEach { key ->
            add { RuleRow(key, names, ContextBudget.compactLabel(limits.getValue(key))) { editing = key } }
        }
        add { AddRuleRow(stringResource(R.string.model_limits_add), stringResource(R.string.model_limits_desc)) { editing = NEW } }
    })
    val open = editing ?: return
    val before = open.takeIf { it != NEW }
    var typed by rememberSaveable(open) { mutableStateOf(before?.let(limits::get)?.let(::tokensText).orEmpty()) }
    val tokens = parseTokens(typed)
    fun save(changed: Map<String, Int>) { scope.launch { viewModel.settings.settingsManager.contextLimits.save(changed) }; editing = null }
    ModelRuleDialog(
        title = stringResource(R.string.model_limits_add), description = stringResource(R.string.model_limits_desc),
        initial = before, choices = choices, names = names, valid = tokens != null,
        onSave = { save(limits - setOfNotNull(before) + (it to checkNotNull(tokens))) },
        onDelete = { save(limits - setOfNotNull(before)) }, onDismiss = { editing = null },
    ) {
        NumberField(
            stringResource(R.string.model_limits_tokens), typed, typed.isNotEmpty() && tokens == null,
            stringResource(R.string.model_limits_hint), letters = true,
        ) { typed = it }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            COMMON.forEach { size ->
                FilterChip(tokens == size, { typed = ContextBudget.compactLabel(size) }, { Text(ContextBudget.compactLabel(size)) })
            }
        }
    }
}

/** Short if it says exactly the same. */
private fun tokensText(tokens: Int): String = ContextBudget.compactLabel(tokens).takeIf { parseTokens(it) == tokens } ?: tokens.toString()

/** Stands for a rule that does not exist yet. */
internal const val NEW = "+"
