package com.newoether.agora.ui.settings.datacontrol

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.ui.settings.SettingsGroupLabel
import com.newoether.agora.ui.settings.SettingsGroupRow
import com.newoether.agora.ui.settings.SettingsItem

@Composable
internal fun NoirField(
    value: String,
    onValue: (String) -> Unit,
    label: Int,
    enabled: Boolean,
    keyboard: KeyboardType = KeyboardType.Text,
    transformation: VisualTransformation = VisualTransformation.None,
    trailing: (@Composable () -> Unit)? = null,
) = OutlinedTextField(
    value, onValue, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true,
    label = { Text(stringResource(label)) }, trailingIcon = trailing, visualTransformation = transformation,
    keyboardOptions = KeyboardOptions(keyboardType = keyboard), shape = RoundedCornerShape(16.dp),
)

@Composable
internal fun NoirAction(icon: ImageVector, title: Int, info: String?, enabled: Boolean, onClick: () -> Unit) = SettingsItem(
    headlineContent = { Text(stringResource(title), if (info == null) Modifier.padding(vertical = 6.dp) else Modifier) },
    supportingContent = info?.let { { Text(it) } },
    leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
    modifier = Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick).alpha(if (enabled) 1f else 0.5f),
)

@Composable
internal fun NoirSwitch(
    icon: ImageVector, title: Int, info: Int?, on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit,
) = SettingsItem(
    headlineContent = { Text(stringResource(title)) },
    supportingContent = info?.let { { Text(stringResource(it)) } },
    leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
    trailingContent = { Switch(on, onCheckedChange = null, enabled = enabled) },
    modifier = Modifier.toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = onChange),
)

@Composable
internal fun NoirNote(text: String, isError: Boolean = false) = Text(
    text, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium,
    color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
internal fun NoirListLabel(title: Int) {
    Spacer(Modifier.height(24.dp))
    SettingsGroupLabel(stringResource(title))
}

/** One chat in a list of [count], with what can be done with it. */
@Composable
internal fun NoirChatRow(
    index: Int, count: Int, title: String, action: Int, enabled: Boolean, onOptions: (() -> Unit)?, onAction: () -> Unit,
) = SettingsGroupRow(index, count) {
    SettingsItem(
        headlineContent = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        trailingContent = { Row {
            onOptions?.let { TextButton(it, enabled = enabled) { Text(stringResource(R.string.noir_sync_options)) } }
            TextButton(onAction, enabled = enabled) { Text(stringResource(action)) }
        } },
        endPadding = 8.dp,
    )
}
