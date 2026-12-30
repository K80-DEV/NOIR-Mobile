package com.newoether.agora.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.newoether.agora.R
import com.newoether.agora.viewmodel.Staying

/** Wait until a slow tool is done, or go on without it. */
@Composable
internal fun StayingItem() {
    val context = LocalContext.current
    val on by remember { Staying.on(context) }.collectAsState()
    val stays = on != false
    SettingsItem(
        headlineContent = { Text(stringResource(R.string.stay_title)) },
        supportingContent = { Text(stringResource(R.string.stay_desc)) },
        leadingContent = { Icon(Icons.Rounded.HourglassTop, null, tint = MaterialTheme.colorScheme.primary) },
        trailingContent = { Switch(stays, onCheckedChange = { Staying.turn(context, it) }) },
        modifier = Modifier.clickable { Staying.turn(context, !stays) },
    )
}
