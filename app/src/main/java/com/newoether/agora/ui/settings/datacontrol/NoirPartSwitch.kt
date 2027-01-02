package com.newoether.agora.ui.settings.datacontrol

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.newoether.agora.R
import com.newoether.agora.sync.noir.NoirSyncPart
import com.newoether.agora.ui.settings.SettingsGroup
import com.newoether.agora.viewmodel.ChatViewModel

/** Whether the settings of this page sync. The same switch as in the list of NOIR Sync. Nothing without a server. */
@Composable
internal fun NoirPartSwitch(viewModel: ChatViewModel, part: NoirSyncPart) {
    val account by viewModel.noir.account.collectAsState()
    if (account == null) return
    val parts = viewModel.noir.sync.parts
    val off by parts.off.collectAsState()
    SettingsGroup(items = listOf({ NoirSwitch(Icons.Rounded.Sync, R.string.noir_part_page, R.string.noir_part_page_desc, part.key !in off) { parts.turn(part, it) } }))
}
