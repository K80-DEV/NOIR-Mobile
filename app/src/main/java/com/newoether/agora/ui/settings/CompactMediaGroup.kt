package com.newoether.agora.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import com.newoether.agora.R
import com.newoether.agora.data.CompactMedia
import com.newoether.agora.data.CompactMediaStore
import com.newoether.agora.data.MediaKind
import kotlinx.coroutines.launch

private class KindLook(@StringRes val title: Int, @StringRes val about: Int?, val icon: ImageVector)

private fun MediaKind.look() = when (this) {
    MediaKind.PICTURES -> KindLook(R.string.compact_media_pictures, null, Icons.Rounded.Image)
    MediaKind.VIDEOS -> KindLook(R.string.compact_media_videos, null, Icons.Rounded.Movie)
    MediaKind.PAGES -> KindLook(R.string.compact_media_pages, null, Icons.Rounded.PictureAsPdf)
    MediaKind.TOOLS -> KindLook(R.string.compact_media_tools, R.string.compact_media_tools_desc, Icons.Rounded.Smartphone)
    MediaKind.FILES -> KindLook(R.string.compact_media_files, R.string.compact_media_files_desc, Icons.Rounded.Description)
}

/** One switch for each kind of media: on means that the compact model gets a note instead. */
@Composable
internal fun CompactMediaGroup(store: CompactMediaStore, preservesContext: Boolean) {
    val media by remember(store) { store.settings }.collectAsState(CompactMedia())
    val scope = rememberCoroutineScope()
    fun change(change: (CompactMedia) -> CompactMedia) { scope.launch { store.change(change) } }
    SettingsGroup(title = stringResource(R.string.compact_media), items = buildList {
        add { SettingsItem(headlineContent = { Text(stringResource(R.string.compact_media_desc)) }) }
        MediaKind.entries.forEach { kind ->
            add {
                val look = kind.look()
                SwitchRow(look.title, look.about, look.icon, media.leavesOut(kind)) { on -> change { it.with(kind, on) } }
            }
        }
        if (preservesContext) add {
            SwitchRow(R.string.compact_media_preserved, R.string.compact_media_preserved_desc, Icons.Rounded.Bolt, media.preserved) { on -> change { it.copy(preserved = on) } }
        }
    })
}

@Composable
internal fun SwitchRow(@StringRes title: Int, @StringRes about: Int?, icon: ImageVector, on: Boolean, onChange: (Boolean) -> Unit) = SettingsItem(
    headlineContent = { Text(stringResource(title)) },
    supportingContent = about?.let { { Text(stringResource(it)) } },
    leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
    trailingContent = { Switch(on, onChange) },
    modifier = Modifier.clickable { onChange(!on) },
)
