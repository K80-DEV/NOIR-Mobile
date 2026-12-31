package com.newoether.agora.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Timelapse
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.newoether.agora.R
import com.newoether.agora.data.Speeds
import com.newoether.agora.ui.chat.bottombar.windowText
import com.newoether.agora.ui.components.NoirDropdownMenu
import com.newoether.agora.ui.components.NoirDropdownMenuItem

/** The counter above the input, and the time it looks back. */
@Composable
internal fun SpeedGroup() {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val chosen by remember { Speeds.choice(context) }.collectAsState()
    val choice = chosen ?: return
    var open by remember { mutableStateOf(false) }
    SettingsGroup(
        title = stringResource(R.string.speed_title),
        items = buildList {
            add {
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.speed_show)) },
                    supportingContent = { Text(stringResource(R.string.speed_show_desc)) },
                    leadingContent = { Icon(Icons.Rounded.Speed, null, tint = MaterialTheme.colorScheme.primary) },
                    trailingContent = { Switch(choice.on, onCheckedChange = { Speeds.choose(context, choice.copy(on = it)) }) },
                    modifier = Modifier.clickable { Speeds.choose(context, choice.copy(on = !choice.on)) },
                )
            }
            if (choice.on) add {
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.speed_window)) },
                    supportingContent = { Text(stringResource(R.string.speed_window_desc)) },
                    leadingContent = { Icon(Icons.Rounded.Timelapse, null, tint = MaterialTheme.colorScheme.primary) },
                    trailingContent = {
                        Box {
                            Text(windowText(choice.minutes, locale), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                            NoirDropdownMenu(
                                expanded = open,
                                onDismissRequest = { open = false },
                                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                            ) {
                                for (minutes in Speeds.WINDOWS_MINUTES) NoirDropdownMenuItem(
                                    text = { Text(windowText(minutes, locale)) },
                                    leadingIcon = { if (minutes == choice.minutes) Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary) },
                                    onClick = { Speeds.choose(context, choice.copy(minutes = minutes)); open = false },
                                )
                            }
                        }
                    },
                    modifier = Modifier.clickable { open = true },
                )
            }
        },
    )
}
