package com.newoether.agora.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AllInclusive
import androidx.compose.material.icons.rounded.AlternateEmail
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.profile.ProfileFields
import com.newoether.agora.profile.SendRule
import com.newoether.agora.profile.Sending
import com.newoether.agora.profile.text
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

private val KINDS = listOf("app" to R.string.sending_app, "account" to R.string.sending_account, "contact" to R.string.sending_contact)

/** How the agent signs and writes what it sends for the user. One rule can be open at a time. */
@Composable
internal fun SendingRules(fields: ProfileFields, save: (Map<String, JsonElement>) -> Unit) {
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var adding by rememberSaveable { mutableStateOf(false) }
    val rules = Sending.rules(fields)
    val all = rules.find { it.key == Sending.ALL } ?: SendRule(Sending.ALL)
    ProfileHint(R.string.sending_hint)
    for (rule in listOf(all.copy(sign = all.sign.ifEmpty { Sending.STANDARD })) + rules.filter { it.key != Sending.ALL }) key(rule.key) {
        val every = rule.key == Sending.ALL
        SettingsGroup(items = listOfNotNull(
            {
                SettingsItem(
                    headlineContent = { Text(if (every) stringResource(R.string.sending_all) else rule.target) },
                    supportingContent = { Text(shown(fields, rule.sign)) },
                    leadingContent = { Icon(when (rule.kind) {
                        "app" -> Icons.Rounded.Apps
                        "account" -> Icons.Rounded.AlternateEmail
                        "contact" -> Icons.Rounded.Person
                        else -> Icons.Rounded.AllInclusive
                    }, null, tint = MaterialTheme.colorScheme.primary) },
                    modifier = Modifier.clickable { open = if (open == rule.key) null else rule.key },
                )
            },
            if (open != rule.key) null else {
                {
                    val options = (if (every) emptyList() else listOf("" to shown(fields, ""))) + (Sending.SIGNS.keys + Sending.own(fields).keys).map { it to shown(fields, it) }
                    SpeechDropdownItem(
                        title = stringResource(R.string.sending_sign), description = "", icon = Icons.Rounded.Draw, selectedLabel = shown(fields, rule.sign),
                        options = options, selectedKey = rule.sign, onSelect = { save(mapOf(rule.key to rule.copy(sign = it).json())) },
                    )
                }
            },
        ))
        if (open == rule.key) {
            SavedText(rule.style, Sending.MOST_STYLE, R.string.sending_style, R.string.sending_style_hint) { save(mapOf(rule.key to rule.copy(style = it).json())) }
            if (!every) TextButton(onClick = { open = null; save(mapOf(rule.key to JsonNull)) }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
        }
    }
    SettingsGroup(items = listOf({ SettingsAddItem(label = stringResource(R.string.sending_add), onClick = { adding = true }) }))
    Text(stringResource(R.string.sending_own), style = MaterialTheme.typography.titleSmall)
    ProfileHint(R.string.sending_own_hint)
    for ((id, text) in Sending.own(fields)) key(id) {
        SavedText(text, Sending.MOST_TEXT, R.string.sending_sign, needed = true, lines = true) { save(mapOf(id to JsonPrimitive(it))) }
        TextButton(onClick = { save(mapOf(id to JsonNull)) }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
    }
    SettingsGroup(items = listOf({
        SettingsAddItem(label = stringResource(R.string.sending_own_add), onClick = { save(mapOf(Sending.newOwn() to JsonPrimitive("Best,\n[Name]"))) })
    }))
    if (adding) NewRule({ adding = false }) { key ->
        adding = false
        open = key
        if (rules.none { it.key == key }) save(mapOf(key to SendRule(key, sign = if (key.startsWith("send.contact")) "name" else Sending.STANDARD).json()))
    }
}

@Composable
private fun shown(fields: ProfileFields, sign: String): String = when (sign) {
    "" -> stringResource(R.string.sending_same)
    "none" -> stringResource(R.string.sending_none)
    else -> (Sending.SIGNS[sign] ?: fields.text(sign).ifEmpty { Sending.SIGNS.getValue(Sending.STANDARD) })
}

@Composable
private fun NewRule(dismiss: () -> Unit, add: (String) -> Unit) {
    var kind by rememberSaveable { mutableStateOf("app") }
    var target by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = dismiss, title = { Text(stringResource(R.string.sending_add)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KINDS.forEach { (id, label) -> FilterChip(kind == id, { kind = id }, { Text(stringResource(label)) }) }
                }
                OutlinedTextField(target, { target = it.take(120) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.sending_for)) })
            }
        },
        confirmButton = { TextButton(enabled = target.isNotBlank(), onClick = { Sending.key(target, kind)?.let(add) }) { Text(stringResource(R.string.sending_add_yes)) } },
        dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
