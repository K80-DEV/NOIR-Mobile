package com.newoether.agora.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Check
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.data.CustomProviderConfig
import com.newoether.agora.data.canonicalCustomModelId
import com.newoether.agora.data.modelAliasDisplayName
import com.newoether.agora.data.providerDisplayName
import com.newoether.agora.data.providerRule
import com.newoether.agora.model.ModelId
import com.newoether.agora.ui.components.AgoraDropdownMenu
import com.newoether.agora.ui.components.AgoraDropdownMenuItem
import com.newoether.agora.util.Constants
import com.newoether.agora.viewmodel.ChatViewModel

/** The names behind the keys of rules for models. */
internal class RuleNames(private val aliases: Map<String, String>, private val custom: List<CustomProviderConfig>, private val all: String) {
    fun provider(key: String): String = providerDisplayName(ModelId.parse(key).providerName, custom)

    fun model(key: String): String = if (key.endsWith(':')) all else modelAliasDisplayName(key, aliases, custom)

    /** Every key that a rule can have: those of the enabled models and their providers, by name. */
    fun choices(enabled: Set<String>, used: Set<String>): List<String> {
        val models = enabled.mapTo(linkedSetOf()) { canonicalCustomModelId(it, custom) } + used
        val providers = models.mapTo(linkedSetOf()) { providerRule(ModelId.parse(it).providerName) }
        return (providers + models).sortedWith(compareBy({ provider(it).lowercase() }, { !it.endsWith(':') }, { model(it).lowercase() }))
    }
}

@Composable
internal fun rememberRuleNames(viewModel: ChatViewModel): RuleNames {
    val aliases by viewModel.settings.modelAliases.collectAsState()
    val custom by viewModel.settings.customProviders.collectAsState()
    return RuleNames(aliases, custom, stringResource(R.string.model_rule_all))
}

/**
 * Asks for a provider, one of its models or all of them, and what [fields] holds.
 * [initial] is the rule to change, null for a new one.
 */
@Composable
internal fun ModelRuleDialog(
    title: String,
    description: String,
    initial: String?,
    choices: List<String>,
    names: RuleNames,
    valid: Boolean,
    onSave: (String) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
    fields: @Composable ColumnScope.() -> Unit,
) {
    var key by rememberSaveable { mutableStateOf(initial) }
    val provider = key?.let { providerRule(ModelId.parse(it).providerName) }
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = onDismiss,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.widthIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(description, style = MaterialTheme.typography.bodyMedium)
                PickField(
                    stringResource(R.string.model_rule_provider), choices.filter { it.endsWith(':') }, provider, names::provider,
                ) { key = it }
                if (provider != null) PickField(
                    stringResource(R.string.model_rule_model), choices.filter { it.startsWith(provider) }, key, names::model,
                ) { key = it }
                fields()
            }
        },
        confirmButton = {
            TextButton(enabled = key != null && valid, onClick = { onSave(checkNotNull(key)) }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            if (initial != null) TextButton(onClick = onDelete) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun PickField(label: String, choices: List<String>, picked: String?, name: (String) -> String, onPick: (String) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Box {
        OutlinedTextField(
            value = picked?.let(name).orEmpty(), onValueChange = {}, readOnly = true, singleLine = true, label = { Text(label) },
            trailingIcon = { Icon(Icons.Rounded.ArrowDropDown, null) }, modifier = Modifier.fillMaxWidth(),
        )
        // The field itself would take the tap to place a cursor.
        Box(Modifier.matchParentSize().clickable(role = Role.DropdownList, onClickLabel = label) { open = true })
        AgoraDropdownMenu(open, { open = false }, Modifier.heightIn(max = 360.dp), containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            choices.forEach { choice ->
                AgoraDropdownMenuItem(
                    text = { Text(name(choice)) },
                    leadingIcon = { if (choice == picked) Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary) },
                    onClick = { onPick(choice); open = false },
                )
            }
        }
    }
}

/** A row for one rule: the provider, the model and the value. */
@Composable
internal fun RuleRow(key: String, names: RuleNames, value: String, onClick: () -> Unit) = SettingsItem(
    headlineContent = { Text(if (key.endsWith(':')) names.provider(key) else names.model(key)) },
    supportingContent = { Text(if (key.endsWith(':')) names.model(key) else names.provider(key)) },
    trailingContent = { Text(value, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) },
    modifier = Modifier.clickable(onClick = onClick),
)

@Composable
internal fun AddRuleRow(text: String, description: String?, onClick: () -> Unit) = SettingsItem(
    headlineContent = { Text(text) },
    supportingContent = description?.let { { Text(it) } },
    leadingContent = { Icon(Icons.Rounded.Add, null, tint = MaterialTheme.colorScheme.primary) },
    modifier = Modifier.clickable(onClick = onClick),
)

@Composable
internal fun NumberField(label: String, value: String, problem: Boolean, hint: String? = null, letters: Boolean = false, onChange: (String) -> Unit) =
    OutlinedTextField(
        value = value, onValueChange = { onChange(it.take(NUMBER_MAX)) }, singleLine = true, isError = problem,
        label = { Text(label) }, supportingText = hint?.let { { Text(it) } }, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = if (letters) KeyboardType.Text else KeyboardType.Decimal),
    )

private const val NUMBER_MAX = 16

/** An amount as people type it, with a comma or a point. */
internal fun parseAmount(text: String): Double? =
    text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 && it <= AMOUNT_MAX }

private const val AMOUNT_MAX = 1_000_000.0

/** Local models cost nothing, so they need no price. */
internal fun List<String>.withoutLocal(): List<String> = filterNot { it.startsWith("${Constants.PROVIDER_LOCAL}:") }
