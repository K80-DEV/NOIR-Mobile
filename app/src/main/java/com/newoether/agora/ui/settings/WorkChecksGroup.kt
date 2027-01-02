package com.newoether.agora.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Rule
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.data.modelAliasDisplayName
import com.newoether.agora.ui.components.NoirDropdownMenu
import com.newoether.agora.ui.components.NoirDropdownMenuItem
import com.newoether.agora.ui.tasks.PhoneModelPicker
import com.newoether.agora.viewmodel.ChatViewModel
import com.newoether.agora.viewmodel.work.SecondLook
import com.newoether.agora.viewmodel.work.WorkOptions
import com.newoether.agora.viewmodel.work.WorkRule
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Who else looks at the AI's work on files, and the user's own rules for it. */
@Composable
internal fun WorkChecksGroup(viewModel: ChatViewModel) {
    val store = viewModel.settings.settingsManager.workChecks
    val options by store.options.collectAsState(WorkOptions())
    val scope = rememberCoroutineScope()
    var editing by rememberSaveable { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    val aliases by viewModel.settings.modelAliases.collectAsState()
    val custom by viewModel.settings.customProviders.collectAsState()
    fun change(change: (WorkOptions) -> WorkOptions) { scope.launch { store.change(change) } }
    SettingsGroup(title = stringResource(R.string.work_checks_group), items = buildList {
        add { SecondLookRow(options.review) { look -> change { it.copy(review = look) } } }
        if (options.review != SecondLook.OFF) add {
            SettingsItem(
                headlineContent = { Text(stringResource(R.string.work_checks_model)) },
                supportingContent = { Text(options.reviewModel?.let { modelAliasDisplayName(it, aliases, custom) } ?: stringResource(R.string.title_gen_current_model)) },
                leadingContent = { Icon(Icons.Rounded.Layers, null, tint = MaterialTheme.colorScheme.primary) },
                modifier = Modifier.clickable { picking = true },
            )
        }
        add {
            SettingsItem(
                headlineContent = { Text(stringResource(R.string.work_checks_rules)) },
                supportingContent = { Text(if (options.rules.isEmpty()) stringResource(R.string.work_checks_rules_desc) else options.rules.joinToString(", ") { it.files ?: it.command.orEmpty() }) },
                leadingContent = { Icon(Icons.Rounded.Rule, null, tint = MaterialTheme.colorScheme.primary) },
                modifier = Modifier.clickable { editing = true },
            )
        }
    })
    if (picking) PhoneModelPicker(viewModel, options.reviewModel, true, { id -> change { it.copy(reviewModel = id) }; picking = false }, { picking = false })
    if (editing) RulesDialog(options.rules, onSave = { rules -> change { it.copy(rules = rules) }; editing = false }, onDismiss = { editing = false })
}

@Composable
private fun SecondLook.text() = stringResource(
    when (this) {
        SecondLook.OFF -> R.string.work_checks_look_off
        SecondLook.OWN -> R.string.work_checks_look_own
        SecondLook.ALWAYS -> R.string.work_checks_look_always
    },
)

@Composable
private fun SecondLookRow(now: SecondLook, onPick: (SecondLook) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        SettingsItem(
            headlineContent = { Text(stringResource(R.string.work_checks_look)) },
            supportingContent = { Text(now.text() + "\n" + stringResource(R.string.work_checks_look_desc)) },
            leadingContent = { Icon(Icons.Rounded.Visibility, null, tint = MaterialTheme.colorScheme.primary) },
            modifier = Modifier.clickable { open = true },
        )
        NoirDropdownMenu(open, { open = false }, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            SecondLook.entries.forEach { look ->
                NoirDropdownMenuItem(
                    text = { Text(look.text()) },
                    leadingIcon = { if (look == now) Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary) },
                    onClick = { onPick(look); open = false },
                )
            }
        }
    }
}

private val PRETTY = Json { prettyPrint = true; prettyPrintIndent = " " }
private const val EXAMPLE = """[{"files": "db/migrations/*", "require": "*migrate*--check*"}, {"command": "git push --force*", "refuse": "Ask me first."}]"""

@Composable
private fun RulesDialog(rules: List<WorkRule>, onSave: (List<WorkRule>) -> Unit, onDismiss: () -> Unit) {
    var text by rememberSaveable { mutableStateOf(if (rules.isEmpty()) "" else PRETTY.encodeToString(rules)) }
    val read = remember(text) { WorkOptions.rules(text) }
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.work_checks_rules)) },
        text = {
            Column {
                Text(stringResource(R.string.work_checks_rules_how), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = text, onValueChange = { text = it }, isError = read == null, minLines = 4, maxLines = 12,
                    placeholder = { Text(EXAMPLE, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    supportingText = if (read == null) ({ Text(stringResource(R.string.work_checks_rules_wrong)) }) else null,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = { read?.let(onSave) }, enabled = read != null) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
