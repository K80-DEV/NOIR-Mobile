package com.newoether.agora.ui.settings.datacontrol

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.SyncProblem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.sync.noir.NoirBinding
import com.newoether.agora.sync.noir.NoirReview

/** What waits for the user's decision. A chat is listed once, although its two copies can have different IDs. */
internal fun noirChoices(
    review: NoirReview,
    onPhone: Map<String, String>,
    onServer: Map<String, String>,
    links: List<NoirBinding>,
    accountData: String,
    unknown: String,
): List<NoirChatOptions> = buildList {
    if (review.items.isNotEmpty()) add(NoirChatOptions("", accountData, onPhone = true, accountData = true))
    val chats = review.chats.filter { it in onPhone }
    chats.forEach { add(NoirChatOptions(it, onPhone.getValue(it), onPhone = true)) }
    val listed = chats + links.filter { it.localId in chats }.map { it.remoteId }
    // The phone no longer has these. The server's ID is the one that both lists know.
    (review.chats - listed.toSet())
        .map { id -> links.firstOrNull { it.localId == id }?.remoteId ?: id }.distinct()
        .forEach { add(NoirChatOptions(it, onServer[it] ?: unknown, onPhone = false)) }
}

@Composable
internal fun NoirChoicesRow(count: Int, onClick: () -> Unit) = ListItem(
    headlineContent = { Text(stringResource(R.string.noir_sync_choose)) },
    leadingContent = { Icon(Icons.Rounded.SyncProblem, null) },
    trailingContent = { Row(verticalAlignment = Alignment.CenterVertically) {
        Text(count.toString(), style = MaterialTheme.typography.titleMedium)
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null)
    } },
    colors = ListItemDefaults.colors(
        containerColor = MaterialTheme.colorScheme.errorContainer,
        headlineColor = MaterialTheme.colorScheme.onErrorContainer,
        leadingIconColor = MaterialTheme.colorScheme.onErrorContainer,
        trailingIconColor = MaterialTheme.colorScheme.onErrorContainer,
    ),
    modifier = Modifier.clickable(onClick = onClick),
)

@Composable
internal fun NoirChoicesList(
    choices: List<NoirChatOptions>,
    accountItems: List<String>,
    busy: Boolean,
    error: String?,
    modifier: Modifier,
    onOpen: (NoirChatOptions) -> Unit,
) = LazyColumn(modifier.fillMaxSize()) {
    item {
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        val text = when {
            error != null -> error
            choices.isNotEmpty() -> stringResource(R.string.noir_sync_keep_info)
            busy -> ""
            else -> stringResource(R.string.noir_sync_choose_done)
        }
        Text(text, Modifier.padding(16.dp),
            color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
    }
    items(choices, key = { "choice:${it.id}" }) { choice ->
        ListItem(
            headlineContent = { Text(choice.title) },
            supportingContent = if (choice.accountData) ({ Text(accountItems.joinToString()) }) else null,
            trailingContent = { TextButton(enabled = !busy, onClick = { onOpen(choice) }) {
                Text(stringResource(R.string.noir_sync_options))
            } },
        )
    }
}
