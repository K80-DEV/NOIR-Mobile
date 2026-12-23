package com.newoether.agora.ui.settings.datacontrol

import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.data.LocalModelOffer
import com.newoether.agora.data.LocalModelOffer.State
import com.newoether.agora.data.ModelDownloadSource
import com.newoether.agora.speech.formatSize

/** The local models of a backup: what to download, and why a model is not in that list. */
@Composable
internal fun ImportLocalModels(
    offers: List<LocalModelOffer>,
    chosen: Set<LocalModelOffer>,
    onToggle: (LocalModelOffer) -> Unit,
    metered: Boolean = LocalContext.current.let { context -> remember(context) { context.isMetered() } },
    free: Long = LocalContext.current.let { context -> remember(context) { context.filesDir.usableSpace } },
) {
    val downloads = offers.filter { it.state == State.DOWNLOAD }
    val needed = chosen.sumOf { it.size }
    Column {
        Text(stringResource(R.string.import_models), style = MaterialTheme.typography.bodyMedium)
        if (downloads.isNotEmpty()) {
            Note(stringResource(R.string.import_models_total, formatSize(needed), ModelDownloadSource.DEFAULT.label))
            downloads.forEach { offer ->
                Row(
                    Modifier.fillMaxWidth()
                        .toggleable(offer in chosen, role = Role.Checkbox, onValueChange = { onToggle(offer) })
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = offer in chosen, onCheckedChange = null, modifier = Modifier.padding(8.dp))
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(offer.saved.name, style = MaterialTheme.typography.bodyMedium)
                        val format = offer.model?.takeIf { it.tensor != null }?.let { " · ${it.quantization}" }.orEmpty()
                        Text(
                            formatSize(offer.size) + format,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        if (needed > 0 && metered) Note(stringResource(R.string.import_models_metered), warning = true)
        if (needed + SPARE_BYTES > free && needed > 0) {
            Note(stringResource(R.string.import_models_space, formatSize(needed), formatSize(free)), warning = true)
        }
        Names(R.string.import_models_have, offers, State.ON_PHONE)
        Names(R.string.import_models_own, offers, State.OWN_FILE)
        Names(R.string.import_models_none, offers, State.UNAVAILABLE)
    }
}

@Composable
private fun Names(text: Int, offers: List<LocalModelOffer>, state: State) {
    val names = offers.filter { it.state == state }.joinToString { it.saved.name }
    if (names.isNotEmpty()) Note(stringResource(text, names))
}

@Composable
private fun Note(text: String, warning: Boolean = false) = Text(
    text,
    Modifier.padding(top = 4.dp),
    style = MaterialTheme.typography.bodySmall,
    color = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
)

private fun Context.isMetered(): Boolean =
    getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true

private const val SPARE_BYTES = 64L * 1024 * 1024
