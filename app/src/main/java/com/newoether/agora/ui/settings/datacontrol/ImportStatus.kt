package com.newoether.agora.ui.settings.datacontrol

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.newoether.agora.R
import com.newoether.agora.service.ImportSession
import com.newoether.agora.viewmodel.ChatViewModel

/** Shown over every screen: chats must not change while an import replaces them. */
@Composable
internal fun ImportStatus(viewModel: ChatViewModel) {
    val manager = viewModel.importExport
    ImportStatus(manager.session, manager::skipModelDownloads)
}

@Composable
internal fun ImportStatus(session: ImportSession, onSkipModels: () -> Unit) {
    val running by session.running.collectAsState()
    val notice by session.notice.collectAsState()
    running?.let {
        NativeDataProgressDialog(
            title = stringResource(R.string.importing_label),
            progress = it.shown,
            models = it.models,
            onSkipModels = onSkipModels,
            note = stringResource(R.string.import_background_info),
            onCancel = if (it.canCancel) session::cancel else null,
        )
    }
    notice?.takeIf { running == null }?.let { text ->
        AlertDialog(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            onDismissRequest = session::dismissNotice,
            title = { Text(stringResource(R.string.data_import_title), fontWeight = FontWeight.Bold) },
            text = { Text(text) },
            confirmButton = { TextButton(session::dismissNotice) { Text(stringResource(R.string.ok)) } },
        )
    }
}
