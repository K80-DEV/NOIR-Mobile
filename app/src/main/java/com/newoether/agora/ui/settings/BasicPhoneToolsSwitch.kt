package com.newoether.agora.ui.settings

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.assistant.BasicPhoneTools
import com.newoether.agora.ui.components.NoirDropdownMenuItem

@Composable
internal fun BasicPhoneToolsItem() {
    val context = LocalContext.current
    val on by remember { BasicPhoneTools.on(context) }.collectAsState()
    SettingsItem(
        modifier = Modifier.toggleable(on == true) { BasicPhoneTools.turn(context, it) },
        headlineContent = { Text(stringResource(R.string.low_context_phone)) },
        supportingContent = { Text(stringResource(R.string.low_context_phone_desc)) },
        leadingContent = { Icon(Icons.Rounded.PhoneAndroid, null, tint = MaterialTheme.colorScheme.primary) },
        trailingContent = { Switch(on == true, onCheckedChange = null) },
    )
}

/** The same switch in the tools menu of a chat. It counts for all chats. */
@Composable
internal fun BasicPhoneToolsMenuItem(iconSize: Dp) {
    val context = LocalContext.current
    val on by remember { BasicPhoneTools.on(context) }.collectAsState()
    NoirDropdownMenuItem(
        text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.PhoneAndroid, null, Modifier.size(iconSize))
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.low_context_phone))
            }
        },
        trailingIcon = { Switch(on == true, { BasicPhoneTools.turn(context, it) }, Modifier.scale(0.7f)) },
        onClick = { BasicPhoneTools.turn(context, on != true) },
    )
}
