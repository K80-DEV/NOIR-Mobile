package com.newoether.agora.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.LocalCafe
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.data.SupportCardStore
import kotlinx.coroutines.launch

private val WAYS = listOf(
    Triple("GitHub Sponsors", Icons.Rounded.Favorite, "https://github.com/sponsors/K80-DEV"),
    Triple("Buy Me a Coffee", Icons.Rounded.LocalCafe, "https://buymeacoffee.com/k80.dev"),
)

/** Somebody who has just begun is not asked. The website uses the same number. */
private const val CHATS_BEFORE_ASKING = 5

/** Ways to support K80.DEV. The server has the same ones on its help page "support". */
@Composable
internal fun SupportNoirGroup(openUrl: (String) -> Unit) = SettingsGroup(
    title = stringResource(R.string.support_noir),
    items = WAYS.map { (name, icon, url) ->
        {
            SettingsItem(
                headlineContent = { Text(name) },
                supportingContent = { Text(stringResource(R.string.support_noir_desc)) },
                leadingContent = { Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                trailingContent = { Icon(Icons.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp)) },
                modifier = Modifier.clickable { openUrl(url) },
            )
        }
    },
)

/** The same in small at the lower end of a new chat, until the user closes it. */
@Composable
internal fun BoxScope.SupportNoirHint(store: SupportCardStore, chats: Int, above: Dp) {
    val wanted by store.wanted.collectAsState(false)
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    // While the keyboard is open there is no room, and the user has begun to write.
    if (!wanted || chats < CHATS_BEFORE_ASKING || WindowInsets.ime.getBottom(LocalDensity.current) > 0) return
    Surface(
        Modifier.align(Alignment.BottomCenter).padding(start = 16.dp, end = 16.dp, bottom = above + 12.dp).widthIn(max = 420.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(Modifier.padding(start = 16.dp, top = 4.dp, bottom = 4.dp)) {
            Column(Modifier.weight(1f).padding(top = 8.dp)) {
                Text(stringResource(R.string.support_noir_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow {
                    WAYS.forEach { (name, _, url) ->
                        TextButton({ runCatching { uriHandler.openUri(url) } }, contentPadding = PaddingValues(end = 16.dp)) { Text(name) }
                    }
                }
            }
            IconButton({ scope.launch { store.save(false) } }) { Icon(Icons.Rounded.Close, stringResource(R.string.support_noir_hide), Modifier.size(18.dp)) }
        }
    }
}
