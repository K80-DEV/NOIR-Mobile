package com.newoether.agora.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.newoether.agora.R
import com.newoether.agora.viewmodel.ChatViewModel
import com.newoether.agora.viewmodel.work.HarnessPart
import com.newoether.agora.viewmodel.work.WorkOptions
import kotlinx.coroutines.launch

/** Each part of the harness with a switch of its own. For people who want to find out what helps their model. */
@Composable
internal fun HarnessGroups(viewModel: ChatViewModel) {
    val store = viewModel.settings.settingsManager.workChecks
    val options by store.options.collectAsState(WorkOptions())
    val scope = rememberCoroutineScope()
    fun off(change: (Set<String>) -> Set<String>) { scope.launch { store.change { it.copy(off = change(it.off)) } } }

    @Composable
    fun Part(part: HarnessPart) {
        val on = part.id !in options.off
        val usable = !part.check || part == HarnessPart.CHECKS || HarnessPart.CHECKS.id !in options.off
        SettingsItem(
            headlineContent = { Text(part.title()) },
            supportingContent = if (part == HarnessPart.CHECKS) ({ Text(stringResource(R.string.work_checks_desc)) }) else null,
            trailingContent = { Switch(checked = on, enabled = usable, onCheckedChange = { off { all -> if (it) all - part.id else all + part.id } }) },
            modifier = Modifier.clickable(enabled = usable) { off { all -> if (on) all + part.id else all - part.id } },
        )
    }
    val parts = HarnessPart.entries.groupBy { it.check }
    SettingsGroup(title = stringResource(R.string.harness_group), items = buildList {
        add { SettingsItem(headlineContent = { Text(stringResource(R.string.harness_about)) }) }
        parts[false].orEmpty().forEach { part -> add { Part(part) } }
    })
    SettingsGroup(title = stringResource(R.string.work_checks), items = buildList {
        parts[true].orEmpty().forEach { part -> add { Part(part) } }
        if (options.off.isNotEmpty()) add {
            SettingsItem(headlineContent = { Text(stringResource(R.string.harness_all_on)) }, modifier = Modifier.clickable { off { emptySet() } })
        }
    })
}

@Composable
private fun HarnessPart.title() = stringResource(
    when (this) {
        HarnessPart.REMIND -> R.string.harness_remind
        HarnessPart.TOGETHER -> R.string.harness_together
        HarnessPart.BACKGROUND -> R.string.harness_background
        HarnessPart.REPEATED -> R.string.harness_repeated
        HarnessPart.TIDY -> R.string.harness_tidy
        HarnessPart.ERROR_LINES -> R.string.harness_error_lines
        HarnessPart.CHECKS -> R.string.work_checks
        HarnessPart.SPEAK -> R.string.harness_speak
        HarnessPart.UNCHECKED -> R.string.harness_unchecked
        HarnessPart.WORSE -> R.string.harness_worse
        HarnessPart.LEFT_OVER -> R.string.harness_left_over
        HarnessPart.CUT_OFF -> R.string.harness_cut_off
        HarnessPart.LOOSE_TYPES -> R.string.harness_loose_types
        HarnessPart.OUTPUT_HINTS -> R.string.harness_output_hints
        HarnessPart.WIDE_SEARCH -> R.string.harness_wide_search
        HarnessPart.USE_EDIT_TOOLS -> R.string.harness_use_edit_tools
        HarnessPart.ONE_BY_ONE -> R.string.harness_one_by_one
    },
)
