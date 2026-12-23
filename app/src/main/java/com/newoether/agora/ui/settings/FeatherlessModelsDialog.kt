package com.newoether.agora.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.newoether.agora.R
import com.newoether.agora.api.FeatherlessCatalog
import com.newoether.agora.api.FeatherlessModel
import com.newoether.agora.api.FeatherlessPage
import java.io.IOException
import java.text.NumberFormat
import kotlinx.coroutines.delay

/** Only the models picked here are saved. [picked] and [onPick] use Featherless' own names. */
@Composable
internal fun FeatherlessModelsDialog(
    picked: Set<String>,
    onPick: (String, Boolean) -> Unit,
    onDismiss: () -> Unit,
    load: suspend (search: String, newest: Boolean, page: Int) -> FeatherlessPage = FeatherlessCatalog::page,
) {
    var search by rememberSaveable { mutableStateOf("") }
    var newest by rememberSaveable { mutableStateOf(false) }
    var images by rememberSaveable { mutableStateOf(false) }
    var tools by rememberSaveable { mutableStateOf(false) }
    var found by remember { mutableStateOf<FeatherlessPage?>(null) }
    var wanted by remember { mutableIntStateOf(1) }
    var attempt by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var problem by remember { mutableStateOf<String?>(null) }
    val list = rememberLazyListState()
    val shown = remember(found, images, tools) {
        found?.models.orEmpty().filter { (!images || it.features?.images == true) && (!tools || it.features?.tools == true) }
    }
    val atEnd by remember { derivedStateOf { list.layoutInfo.run { (visibleItemsInfo.lastOrNull()?.index ?: 0) >= totalItemsCount - AHEAD } } }

    LaunchedEffect(search, newest) {
        found = null
        wanted = 1
        list.scrollToItem(0)
    }
    LaunchedEffect(search, newest, wanted, attempt) {
        loading = true
        problem = null
        // A name is typed letter by letter.
        if (wanted == 1) delay(TYPING_MS)
        try {
            val next = load(search, newest, wanted)
            val before = found?.models.orEmpty().takeIf { wanted > 1 }.orEmpty()
            found = next.copy(models = (before + next.models).distinctBy { it.id }, page = wanted)
        } catch (failure: IOException) {
            problem = failure.message
        }
        loading = false
    }
    LaunchedEffect(atEnd, loading, shown.size) {
        val page = found ?: return@LaunchedEffect
        if (atEnd && !loading && problem == null && page.page < page.pages) wanted = page.page + 1
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.featherless_browse), style = MaterialTheme.typography.titleLarge)
                        found?.let {
                            Text(stringResource(R.string.featherless_found, NumberFormat.getIntegerInstance().format(it.total)),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, stringResource(R.string.provider_close)) }
                }
                OutlinedTextField(
                    value = search, onValueChange = { search = it }, singleLine = true,
                    placeholder = { Text(stringResource(R.string.models_search_hint)) },
                    leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    trailingIcon = if (search.isEmpty()) null else ({
                        IconButton(onClick = { search = "" }) { Icon(Icons.Rounded.Close, stringResource(R.string.models_clear_search)) }
                    }),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                )
                ChipRow {
                    FilterChip(!newest, { newest = false }, { Text(stringResource(R.string.featherless_popular)) })
                    FilterChip(newest, { newest = true }, { Text(stringResource(R.string.featherless_newest)) })
                    FilterChip(images, { images = !images }, { Text(stringResource(R.string.featherless_images)) })
                    FilterChip(tools, { tools = !tools }, { Text(stringResource(R.string.featherless_tools)) })
                }
                ChipRow {
                    FeatherlessCatalog.families.forEach { family ->
                        val chosen = search.trim().equals(family, ignoreCase = true)
                        FilterChip(chosen, { search = if (chosen) "" else family }, { Text(family) })
                    }
                }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                LazyColumn(Modifier.fillMaxSize(), state = list) {
                    items(shown, key = { it.id }) { model ->
                        ModelRow(model, model.id in picked) { onPick(model.id, it) }
                    }
                    item(key = "end") {
                        Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            if (problem != null) {
                                Text(problem.orEmpty(), color = MaterialTheme.colorScheme.error)
                                TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.retry)) }
                            } else if (shown.isEmpty() && !loading) {
                                Text(stringResource(R.string.models_search_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChipRow(content: @Composable () -> Unit) = Row(
    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 24.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
) { content() }

@Composable
private fun ModelRow(model: FeatherlessModel, picked: Boolean, onPick: (Boolean) -> Unit) = SettingsItem(
    modifier = Modifier.clickable { onPick(!picked) },
    headlineContent = { Text(model.id) },
    supportingContent = {
        Text(listOfNotNull(
            model.family.ifEmpty { null },
            model.contextLength.takeIf { it > 0 }?.let { stringResource(R.string.featherless_context, it / 1024) },
            if (model.features?.images == true) stringResource(R.string.featherless_images) else null,
            if (model.features?.tools == true) stringResource(R.string.featherless_tools) else null,
            if (model.gated) stringResource(R.string.featherless_gated) else null,
        ).joinToString(" · "))
    },
    trailingContent = { Checkbox(picked, onCheckedChange = null) },
)

/** Loads the next page this many rows before the end. */
private const val AHEAD = 20
private const val TYPING_MS = 350L
