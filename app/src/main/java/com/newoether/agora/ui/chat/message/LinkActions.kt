package com.newoether.agora.ui.chat.message

import android.content.Intent
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import com.newoether.agora.R

/** After a long press on a link: shows where it leads, and copies, shares or opens it. */
@Composable
internal fun LinkActionsDialog(link: String, onOpen: () -> Unit, onDismiss: () -> Unit) {
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.link_title)) },
        text = { SelectionContainer { Text(link, maxLines = 12, overflow = TextOverflow.Ellipsis) } },
        confirmButton = {
            TextButton({ onDismiss(); clipboard.setText(AnnotatedString(link)) }) { Text(stringResource(R.string.link_copy)) }
        },
        dismissButton = {
            TextButton({
                onDismiss()
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
                runCatching { context.startActivity(Intent.createChooser(send, null)) }
            }) { Text(stringResource(R.string.link_share)) }
            TextButton({ onDismiss(); onOpen() }) { Text(stringResource(R.string.link_open)) }
        },
    )
}
