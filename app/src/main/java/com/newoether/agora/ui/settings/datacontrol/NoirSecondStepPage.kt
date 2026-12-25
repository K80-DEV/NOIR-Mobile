package com.newoether.agora.ui.settings.datacontrol

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.ui.settings.CollapsingSettingsScaffold
import com.newoether.agora.ui.settings.SettingsGroup
import com.newoether.agora.ui.settings.SettingsGroupColumn

/** After a correct password, for an account with a second step. */
@Composable
internal fun NoirSecondStepPage(busy: Boolean, error: String?, onBack: () -> Unit, onCode: (String) -> Unit) {
    var code by remember { mutableStateOf("") }
    BackHandler(onBack = onBack)
    CollapsingSettingsScaffold(title = stringResource(R.string.noir_second_title), onBack = onBack) {
        SettingsGroupColumn {
            NoirNote(stringResource(R.string.noir_second_info))
            SettingsGroup(title = stringResource(R.string.noir_second_title), items = listOf({
                Column(Modifier.padding(16.dp)) {
                    NoirField(code, { code = it.take(30) }, R.string.noir_second_code, !busy)
                }
            }))
            error?.let { NoirNote(it, isError = true) }
            Button(
                enabled = !busy && code.count { !it.isWhitespace() } >= 6,
                onClick = { onCode(code.trim()); code = "" },
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) { Text(stringResource(R.string.noir_sync_sign_in)) }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}
