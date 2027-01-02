package com.newoether.agora.ui.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.sync.noir.NoirSyncPart
import com.newoether.agora.ui.settings.datacontrol.NoirPartSwitch
import com.newoether.agora.viewmodel.ChatViewModel

/** How the AI works, as far as it is a matter of taste. What only breaks things when it is off is in the developer options, see [HarnessGroups]. */
@Composable
internal fun SettingsHarnessPage(viewModel: ChatViewModel, onBack: () -> Unit) {
    val showDocFab by viewModel.settings.showDocumentationFab.collectAsState()
    CollapsingSettingsScaffold(
        title = stringResource(R.string.harness_group),
        onBack = onBack,
        floatingActionButton = { if (showDocFab) DocumentationFab("generation.md") },
    ) {
        SettingsGroupColumn {
            KeepGoingGroup(viewModel)
            WorkChecksGroup(viewModel)
            LongChatGroups(viewModel)
            NoirPartSwitch(viewModel, NoirSyncPart.HARNESS)
        }
        if (showDocFab) Spacer(Modifier.height(80.dp))
    }
}
