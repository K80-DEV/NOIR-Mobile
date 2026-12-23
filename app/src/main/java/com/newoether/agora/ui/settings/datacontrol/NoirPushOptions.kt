package com.newoether.agora.ui.settings.datacontrol

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.newoether.agora.R
import com.newoether.agora.sync.noir.NoirPush
import com.newoether.agora.sync.noir.NoirPushProvider
import com.newoether.agora.sync.noir.NoirPushState
import com.newoether.agora.sync.noir.NoirPushState.Reason
import kotlinx.coroutines.launch

private const val PUSH_APPS = "https://unifiedpush.org/users/distributors/"

@Composable
internal fun NoirPushOptions(push: NoirPush, onOwnConnection: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val chosen by push.provider.collectAsState()
    val state by push.state.collectAsState()
    var installed by remember { mutableStateOf(push.installed()) }
    LifecycleResumeEffect(push) {
        installed = push.installed()
        onPauseOrDispose {}
    }
    LaunchedEffect(state) { if (state != NoirPushState.Ready) onOwnConnection() }
    var testing by remember(chosen) { mutableStateOf(false) }
    var result by remember(chosen, state) { mutableStateOf<String?>(null) }
    val sent = stringResource(R.string.noir_push_test_sent)
    val failed = stringResource(R.string.noir_push_failed_server)
    NoirPushOptionsContent(
        installed, chosen, state, testing, result,
        onChoose = push::choose,
        onAllow = push::allow,
        onRetry = push::retry,
        onTest = {
            testing = true
            result = null
            scope.launch {
                val problem = push.test()
                result = if (problem == null) sent else failed.format(problem)
                testing = false
            }
        },
        onFind = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PUSH_APPS))) } },
    )
}

@Composable
internal fun NoirPushOptionsContent(
    installed: List<NoirPushProvider>,
    chosen: String?,
    state: NoirPushState,
    testing: Boolean,
    result: String?,
    onChoose: (String?) -> Unit,
    onAllow: (String) -> Unit,
    onRetry: () -> Unit,
    onTest: () -> Unit,
    onFind: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.noir_push_title), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
        Column(Modifier.selectableGroup()) {
            Choice(stringResource(R.string.noir_push_own), stringResource(R.string.noir_command_background_info), chosen == null) {
                onChoose(null)
            }
            installed.forEach { app ->
                Choice(stringResource(R.string.noir_push_via, app.label), stringResource(R.string.noir_push_info, app.label), chosen == app.id) {
                    onChoose(app.id)
                }
            }
        }
        if (installed.isEmpty()) {
            Text(stringResource(R.string.noir_push_none), style = MaterialTheme.typography.bodySmall)
            TextButton(onFind) { Text(stringResource(R.string.noir_push_find)) }
        }
        if (chosen == null) return@Column
        when (state) {
            NoirPushState.Off, NoirPushState.Connecting -> Text(stringResource(R.string.noir_push_connecting))
            NoirPushState.Ready -> {
                Text(stringResource(R.string.noir_push_ready))
                TextButton(onTest, enabled = !testing) { Text(stringResource(R.string.noir_push_test)) }
                result?.let { Text(it) }
            }
            is NoirPushState.NeedsOwner -> {
                Text(stringResource(if (state.canAllow) R.string.noir_push_allow_owner else R.string.noir_push_ask_owner, state.host))
                Text(stringResource(R.string.noir_push_fallback), style = MaterialTheme.typography.bodySmall)
                if (state.canAllow) TextButton({ onAllow(state.host) }) { Text(stringResource(R.string.noir_push_allow)) }
                else TextButton(onRetry) { Text(stringResource(R.string.noir_push_retry)) }
            }
            is NoirPushState.Failed -> {
                Text(when (state.reason) {
                    Reason.SERVER -> stringResource(R.string.noir_push_failed_server, state.detail.orEmpty())
                    Reason.SERVER_TOO_OLD -> stringResource(R.string.noir_push_failed_old)
                    Reason.PROVIDER -> stringResource(R.string.noir_push_failed_provider)
                    Reason.PROVIDER_GONE -> stringResource(R.string.noir_push_failed_gone)
                    Reason.PROVIDER_OPEN -> stringResource(R.string.noir_push_failed_open)
                    Reason.NETWORK -> stringResource(R.string.noir_push_failed_network)
                }, color = MaterialTheme.colorScheme.error)
                Text(stringResource(R.string.noir_push_fallback), style = MaterialTheme.typography.bodySmall)
                TextButton(onRetry) { Text(stringResource(R.string.noir_push_retry)) }
            }
        }
    }
}

@Composable
private fun Choice(title: String, info: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onClick).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = null)
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(info, style = MaterialTheme.typography.bodySmall)
        }
    }
}
