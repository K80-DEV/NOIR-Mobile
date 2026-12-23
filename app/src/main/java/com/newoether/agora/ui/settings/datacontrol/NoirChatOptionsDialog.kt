package com.newoether.agora.ui.settings.datacontrol

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import com.newoether.agora.R
import com.newoether.agora.sync.noir.NoirKeep

internal data class NoirChatOptions(val id: String, val title: String, val onPhone: Boolean, val accountData: Boolean = false)

/** Lets the user settle a chat that sync will not change by itself. */
@Composable
internal fun NoirChatOptionsDialog(
    chat: NoirChatOptions,
    onDismiss: () -> Unit,
    onKeep: (NoirKeep) -> Unit,
    onUnlink: () -> Unit,
) {
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = onDismiss,
        title = { Text(chat.title) },
        text = {
            Text(stringResource(
                if (chat.accountData) R.string.noir_sync_keep_info else if (chat.onPhone) R.string.noir_sync_options_info else R.string.noir_sync_options_info_server,
            ))
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                if (chat.onPhone) {
                    TextButton(onClick = { onKeep(NoirKeep.PHONE) }) {
                        Text(stringResource(R.string.noir_sync_keep_phone))
                    }
                    TextButton(onClick = { onKeep(NoirKeep.NOIR) }) {
                        Text(stringResource(R.string.noir_sync_keep_noir))
                    }
                }
                if (!chat.accountData) TextButton(onClick = onUnlink) { Text(stringResource(R.string.noir_sync_unlink)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}
