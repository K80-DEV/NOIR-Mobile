package com.newoether.agora.ui.noir

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.sync.noir.NoirAnswer
import com.newoether.agora.sync.noir.NoirApproval
import com.newoether.agora.sync.noir.NoirConnection
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Asks about commands on the NOIR server, one at a time, on any screen of the app. */
@Composable
internal fun NoirApprovalDialogs(noir: NoirConnection, notify: suspend (String) -> Unit) {
    val waiting by noir.approvals.collectAsState()
    val postponed by noir.postponed.collectAsState()
    val scope = rememberCoroutineScope()
    val gone = stringResource(R.string.noir_command_gone)
    val request = waiting.firstOrNull { it.id !in postponed } ?: return
    key(request.id) {
        NoirApprovalDialog(
            request = request,
            onLater = { noir.postpone(request.id) },
            onAnswer = { approve, always ->
                noir.answer(request.id, approve, always).also { if (it == NoirAnswer.GONE) scope.launch { notify(gone) } }
            },
        )
    }
}

@Composable
internal fun NoirApprovalDialog(
    request: NoirApproval,
    onLater: () -> Unit,
    onAnswer: suspend (approve: Boolean, always: Boolean) -> NoirAnswer,
) {
    val scope = rememberCoroutineScope()
    var sending by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    // The question can appear under a finger that was about to tap something else.
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(READY_MS)
        ready = true
    }
    fun send(approve: Boolean, always: Boolean = false) {
        sending = true
        failed = false
        scope.launch {
            failed = onAnswer(approve, always) == NoirAnswer.FAILED
            sending = false
        }
    }
    // A push message leaves out a long command. It cannot be approved before the server has sent the text.
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = { if (!sending) onLater() },
        title = { Text(stringResource(if (request.isLink) R.string.noir_link_title else if (request.isConnector) R.string.connector_ask_title else R.string.noir_command_title)) },
        text = {
            // Another app that draws over this window must not be able to steer the tap.
            val view = LocalView.current
            SideEffect { view.rootView.filterTouchesWhenObscured = true }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (request.inside != null) stringResource(R.string.noir_link_inside, request.inside)
                    else if (request.isLink) stringResource(R.string.noir_link_from)
                    else stringResource(R.string.noir_command_from, request.service ?: request.tool, request.user),
                    style = MaterialTheme.typography.bodyMedium)
                Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                    val parts = remember(request.preview) { request.preview.lines().flatMap { it.chunked(1000).ifEmpty { listOf("") } } }
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp).padding(12.dp)) {
                        items(parts) { part ->
                            Text(part, style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily(Font(R.font.jetbrains_mono_regular))))
                        }
                    }
                }
                request.site?.let { site ->
                    OutlinedButton(enabled = !sending && ready, onClick = { send(approve = true, always = true) }) {
                        Text(stringResource(R.string.link_open_always, site))
                    }
                }
                if (request.lasting) OutlinedButton(enabled = !sending && ready && request.preview.isNotEmpty(), onClick = { send(approve = true, always = true) }) {
                    // NOIR allows it for this long.
                    Text(stringResource(R.string.connector_allow_minutes, 15))
                }
                if (failed) Text(stringResource(R.string.noir_command_failed), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(enabled = !sending && ready, onClick = { send(false) }) { Text(stringResource(R.string.noir_command_deny)) }
                Button(enabled = !sending && ready && request.preview.isNotEmpty(), onClick = { send(true) }) { Text(stringResource(if (request.isLink) R.string.link_open_once else R.string.noir_command_approve)) }
            }
        },
        dismissButton = {
            TextButton(enabled = !sending, onClick = onLater) { Text(stringResource(R.string.noir_command_later)) }
        },
    )
}

private const val READY_MS = 800L
