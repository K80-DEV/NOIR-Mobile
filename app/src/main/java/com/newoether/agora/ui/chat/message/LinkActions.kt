package com.newoether.agora.ui.chat.message

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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

/** After a long press on a file: everything that can be done with it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FileActionsSheet(name: String, link: String, onPreview: () -> Unit, onSave: () -> Unit, onOpen: () -> Unit, onDismiss: () -> Unit) {
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Text(name, Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        listOf(
            R.string.link_preview to onPreview,
            R.string.save to onSave,
            R.string.link_open_app to onOpen,
            R.string.link_copy to { clipboard.setText(AnnotatedString(link)) },
        ).forEach { (label, act) ->
            Text(
                stringResource(label),
                Modifier.fillMaxWidth().clickable(role = Role.Button) { onDismiss(); act() }.padding(horizontal = 24.dp, vertical = 16.dp),
                style = MaterialTheme.typography.bodyLarge,
            )
        }
        Spacer(Modifier.navigationBarsPadding().height(8.dp))
    }
}
