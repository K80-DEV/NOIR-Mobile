package com.newoether.agora.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.data.TextToSpeechConfig
import com.newoether.agora.speech.TtsException
import com.newoether.agora.speech.TtsVoiceLists
import com.newoether.agora.speech.TtsVoiceMemory
import com.newoether.agora.speech.TtsVoicePreset
import com.newoether.agora.speech.matching

/** The voices of a service: those NOIR knows, those the service lists, and those the user typed in. */
@Composable
internal fun CloudVoiceItem(
    config: TextToSpeechConfig,
    presets: List<TtsVoicePreset>,
    selected: String,
    onSelect: (String) -> Unit,
    load: suspend (TextToSpeechConfig) -> List<TtsVoicePreset> = TtsVoiceLists::load,
) {
    val context = LocalContext.current
    val memory = remember { TtsVoiceMemory(context) }
    var changes by remember { mutableIntStateOf(0) }
    val loaded = remember(config.baseUrl, config.model, changes) { memory.loaded(config) }
    val own = remember(config.baseUrl, config.model, changes) { memory.own(config) }
    // What the service says is newer than what NOIR knew, but a voice must not vanish if the list is short.
    val voices = remember(presets, loaded, own) { (own + loaded + presets).distinctBy { it.id } }
    VoiceItem(
        voices = voices, selected = selected, onSelect = onSelect, own = own.map { it.id }.toSet(),
        onAdd = { memory.add(config, it); changes++; onSelect(it) },
        onRemove = { memory.remove(config, it); changes++ },
        load = if (TtsVoiceLists.requests(config).isEmpty()) null else suspend {
            memory.keepLoaded(config, load(config))
            changes++
        },
        loadAtOnce = loaded.isEmpty(),
    )
}

/** One row that shows the voice and opens a list with a search field. */
@Composable
internal fun VoiceItem(
    voices: List<TtsVoicePreset>,
    selected: String,
    onSelect: (String) -> Unit,
    own: Set<String> = emptySet(),
    onAdd: ((String) -> Unit)? = null,
    onRemove: (String) -> Unit = {},
    load: (suspend () -> Unit)? = null,
    loadAtOnce: Boolean = false,
) {
    var open by remember { mutableStateOf(false) }
    SettingsItem(
        headlineContent = { Text(stringResource(R.string.tts_voice)) },
        supportingContent = { Text(stringResource(R.string.tts_voice_desc)) },
        leadingContent = { Icon(Icons.Rounded.RecordVoiceOver, null, tint = MaterialTheme.colorScheme.primary) },
        trailingContent = {
            Text(
                voices.firstOrNull { it.id == selected }?.label ?: selected.ifBlank { voices.firstOrNull()?.label.orEmpty() },
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.End,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp).fillMaxWidth(0.4f),
            )
        },
        modifier = Modifier.clickable(role = Role.Button) { open = true }.testTag("voice_item"),
    )
    if (open) VoicePicker(voices, selected, own, onAdd, onRemove, load, loadAtOnce, onSelect = { onSelect(it); open = false }, onDismiss = { open = false })
}

@Composable
private fun VoicePicker(
    voices: List<TtsVoicePreset>,
    selected: String,
    own: Set<String>,
    onAdd: ((String) -> Unit)?,
    onRemove: (String) -> Unit,
    load: (suspend () -> Unit)?,
    loadAtOnce: Boolean,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val loading = remember { VoiceLoading() }
    LaunchedEffect(loading.attempt) { if (load != null && (loadAtOnce || loading.attempt > 0)) loading.run(load) }
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.tts_voice), fontWeight = FontWeight.Bold) },
        text = { VoiceList(voices, selected, own, onAdd?.let { add -> { typed -> add(typed); onDismiss() } }, onRemove, onSelect, loading) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.notebook_close)) } },
        dismissButton = if (load == null) null else {
            { TextButton(enabled = !loading.running, onClick = { loading.attempt++ }) { Text(stringResource(R.string.voice_load)) } }
        },
    )
}

internal class VoiceLoading {
    var attempt by mutableIntStateOf(0)
    var running by mutableStateOf(false)
    var problem by mutableStateOf<String?>(null)

    suspend fun run(load: suspend () -> Unit) {
        running = true
        problem = null
        try {
            load()
        } catch (e: TtsException) {
            problem = e.message
        } finally {
            running = false
        }
    }
}

@Composable
internal fun VoiceList(
    voices: List<TtsVoicePreset>,
    selected: String,
    own: Set<String>,
    onAdd: ((String) -> Unit)?,
    onRemove: (String) -> Unit,
    onSelect: (String) -> Unit,
    loading: VoiceLoading,
) {
    var search by remember { mutableStateOf("") }
    val shown = remember(voices, search) { voices.matching(search) }
    val typed = search.trim()
    val list = rememberLazyListState(initialFirstVisibleItemIndex = voices.indexOfFirst { it.id == selected }.coerceAtLeast(0))
    LaunchedEffect(search) { if (search.isNotEmpty()) list.scrollToItem(0) }
    Column {
        OutlinedTextField(
            search, { search = it }, singleLine = true, shape = RoundedCornerShape(24.dp),
            leadingIcon = { Icon(Icons.Rounded.Search, null) }, placeholder = { Text(stringResource(R.string.voice_search)) },
            modifier = Modifier.fillMaxWidth().testTag("voice_search"),
        )
        Text(
            when {
                loading.running -> stringResource(R.string.voice_loading)
                loading.problem != null -> stringResource(R.string.voice_load_failed, loading.problem.orEmpty())
                else -> stringResource(R.string.voice_count, shown.size)
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (loading.problem != null && !loading.running) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        LazyColumn(state = list, modifier = Modifier.heightIn(max = 380.dp).testTag("voice_list")) {
            items(shown, key = { "voice:" + it.id }) { voice ->
                val mine = voice.id in own
                VoiceRow(
                    voice.label, listOfNotNull(voice.id.takeIf { it != voice.label }, if (mine) stringResource(R.string.voice_own) else null).joinToString(" · "),
                    chosen = voice.id == selected, onClick = { onSelect(voice.id) },
                ) {
                    if (mine) IconButton(onClick = { onRemove(voice.id) }) { Icon(Icons.Rounded.Delete, stringResource(R.string.delete)) }
                }
            }
            if (onAdd != null && typed.isNotEmpty() && voices.none { it.id == typed }) item(key = "typed-in") {
                VoiceRow(stringResource(R.string.voice_use_typed, typed), stringResource(R.string.voice_use_typed_info), chosen = false, onClick = { onAdd(typed) }) {
                    Icon(Icons.Rounded.Add, null, tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

@Composable
private fun VoiceRow(title: String, more: String, chosen: Boolean, onClick: () -> Unit, trailing: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(vertical = 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            if (more.isNotEmpty()) Text(more, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (chosen) Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary)
        trailing()
    }
}
