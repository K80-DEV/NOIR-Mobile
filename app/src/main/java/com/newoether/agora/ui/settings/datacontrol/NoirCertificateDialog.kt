package com.newoether.agora.ui.settings.datacontrol

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.sync.noir.NoirCertificate
import com.newoether.agora.sync.noir.NoirSyncApi

/** Shows which server it is before the app sends a password. Without a public certificate, the user has to compare the code. */
@Composable
internal fun NoirCertificateDialog(
    found: NoirCertificate,
    changed: Boolean,
    onDismiss: () -> Unit,
    onAccept: () -> Unit,
) {
    val code = remember(found) { NoirSyncApi.fingerprint(found.encoded) }
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (found.trusted) R.string.noir_certificate_secure_title else R.string.noir_certificate_title), fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(found.address, fontWeight = FontWeight.Bold)
                if (found.trusted) Text(stringResource(R.string.noir_certificate_secure))
                else Text(stringResource(if (changed) R.string.noir_certificate_new else R.string.noir_certificate_unverified),
                    color = MaterialTheme.colorScheme.error)
                if (!found.trusted) Text(stringResource(R.string.noir_certificate_compare))
                SelectionContainer { Text(code, fontFamily = FontFamily.Monospace) }
            }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = { TextButton(onAccept) { Text(stringResource(if (found.trusted) R.string.noir_certificate_continue else R.string.noir_certificate_accept)) } },
    )
}
