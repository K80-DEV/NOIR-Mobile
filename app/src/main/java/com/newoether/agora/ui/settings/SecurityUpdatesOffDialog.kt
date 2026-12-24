package com.newoether.agora.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GppBad
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.newoether.agora.R
import kotlinx.coroutines.delay

internal const val SECURITY_OFF_WAIT_MINUTES = 2

/**
 * Turning off security updates is slow on purpose. The text says how long the wait is, and nothing
 * counts down. Closing the dialog or leaving the app starts the wait again.
 */
@Composable
internal fun SecurityUpdatesOffDialog(onKeep: () -> Unit, onTurnOff: () -> Unit) {
    // Odd while NOIR is in front. It only grows, so even a very short absence starts the wait again.
    var visit by remember { mutableIntStateOf(0) }
    var waited by remember { mutableStateOf(false) }
    var understood by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        visit++
        onPauseOrDispose { waited = false; understood = false; visit++ }
    }
    LaunchedEffect(visit) {
        if (visit % 2 == 0) return@LaunchedEffect
        delay(SECURITY_OFF_WAIT_MINUTES * 60_000L)
        waited = true
    }
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        // A tap beside the dialog must not cost the whole wait.
        properties = DialogProperties(dismissOnClickOutside = false),
        onDismissRequest = onKeep,
        icon = { Icon(Icons.Rounded.GppBad, null, modifier = Modifier.size(40.dp), tint = MaterialTheme.colorScheme.error) },
        title = { Text(stringResource(R.string.noir_update_off_title), fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.noir_update_off_reach), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                Text(stringResource(R.string.noir_update_off_known))
                Text(stringResource(R.string.noir_update_off_result))
                Text(stringResource(R.string.noir_update_off_need))
                Text(stringResource(R.string.noir_update_off_wait, SECURITY_OFF_WAIT_MINUTES), fontWeight = FontWeight.Bold)
                Row(
                    Modifier.fillMaxWidth().toggleable(understood, enabled = waited, role = Role.Checkbox) { understood = it },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = understood, onCheckedChange = null, enabled = waited, modifier = Modifier.padding(end = 12.dp))
                    Text(stringResource(R.string.noir_update_off_understood))
                }
            }
        },
        confirmButton = { Button(onClick = onKeep) { Text(stringResource(R.string.noir_update_off_keep)) } },
        dismissButton = {
            TextButton(
                enabled = waited && understood, onClick = onTurnOff,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.noir_update_off_confirm)) }
        },
    )
}
