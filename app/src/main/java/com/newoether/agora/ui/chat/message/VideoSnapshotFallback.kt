package com.newoether.agora.ui.chat.message

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.viewmodel.ChatViewModel
import com.newoether.agora.viewmodel.canSendSnapshotsInstead
import com.newoether.agora.viewmodel.sendSnapshotsInstead

internal val LocalVideoFallback = compositionLocalOf<ChatViewModel?> { null }

/** Below a failed answer to a Full video. Nothing changes until the user taps it. */
@Composable
internal fun VideoSnapshotFallback(messageId: String) {
    val viewModel = LocalVideoFallback.current ?: return
    val messages by viewModel.messages.collectAsState()
    val loading by viewModel.isLoading.collectAsState()
    if (loading || !canSendSnapshotsInstead(messages, messageId)) return
    OutlinedButton(
        onClick = { viewModel.sendSnapshotsInstead(messageId) },
        modifier = Modifier.padding(top = 4.dp),
    ) { Text(stringResource(R.string.video_send_snapshots_instead)) }
}
