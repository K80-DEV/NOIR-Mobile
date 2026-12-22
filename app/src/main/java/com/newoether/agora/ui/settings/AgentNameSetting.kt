package com.newoether.agora.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Badge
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
import com.newoether.agora.R
import com.newoether.agora.data.AGENT_NAME_MAX
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.data.agentName
import com.newoether.agora.data.saveAgentName
import com.newoether.agora.data.serverAgentName
import kotlinx.coroutines.launch

@Composable
internal fun AgentNameSetting(settings: SettingsManager) {
    val scope = rememberCoroutineScope()
    val own by remember(settings) { settings.agentName }.collectAsState("")
    val fromServer by remember(settings) { settings.serverAgentName }.collectAsState("")
    val automatic = fromServer.ifEmpty { stringResource(R.string.app_name) }
    var editing by rememberSaveable { mutableStateOf(false) }
    SettingsItem(
        headlineContent = { Text(stringResource(R.string.agent_name)) },
        supportingContent = {
            Text(stringResource(R.string.agora_responded, own.ifEmpty { automatic }))
        },
        leadingContent = { Icon(Icons.Rounded.Badge, null, tint = MaterialTheme.colorScheme.primary) },
        modifier = Modifier.clickable { editing = true },
    )
    if (!editing) return
    var text by rememberSaveable { mutableStateOf(own) }
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = { editing = false },
        title = { Text(stringResource(R.string.agent_name)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(AGENT_NAME_MAX) },
                singleLine = true,
                placeholder = { Text(automatic) },
                supportingText = { Text(stringResource(R.string.agent_name_desc, automatic)) },
            )
        },
        confirmButton = {
            TextButton(onClick = {
                scope.launch { settings.saveAgentName(text) }
                editing = false
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = { editing = false }) { Text(stringResource(R.string.cancel)) } },
    )
}
