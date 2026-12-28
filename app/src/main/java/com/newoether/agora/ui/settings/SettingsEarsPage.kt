package com.newoether.agora.ui.settings

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.RestoreFromTrash
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.data.ModelDownloadSource
import com.newoether.agora.ears.Ears
import com.newoether.agora.ears.EarsCar
import com.newoether.agora.ears.EarsPreferences
import com.newoether.agora.ears.EarsSettings
import com.newoether.agora.ears.EarsState
import com.newoether.agora.ears.Strictness
import com.newoether.agora.ears.WhileLocked
import com.newoether.agora.speech.LocalSpeechModelStatus
import com.newoether.agora.speech.LocalSpeechModelStore
import com.newoether.agora.speech.LocalSpeechModels
import com.newoether.agora.speech.formatSize
import kotlinx.coroutines.launch

/** Listening for the name of the assistant: starting it, teaching the name, and which model does it. */
@Composable
internal fun SettingsEarsPage(ears: Ears, models: LocalSpeechModelStore, onBack: () -> Unit) {
    val state by ears.state.collectAsState()
    val settings by ears.preferences.settings.collectAsState()
    val status by models.status.collectAsState()
    val bin by ears.bin.collectAsState()
    val recognition by ears.recognition.collectAsState()
    val scope = rememberCoroutineScope()
    var problem by remember { mutableStateOf<Int?>(null) }
    var heard by remember { mutableStateOf<Int?>(null) }
    val teach = {
        problem = null
        heard = 0
        scope.launch {
            val learned = runCatching { ears.teach { heard = it } }.getOrDefault(false)
            heard = null
            if (!learned) problem = R.string.ears_teach_failed
        }
        Unit
    }
    // What the user wanted when Android had to be asked for the microphone first.
    var wanted by remember { mutableStateOf<(() -> Unit)?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) wanted?.invoke() else problem = R.string.ears_need_microphone
        wanted = null
    }
    // An online service hears what is said after the name, and the teaching. The user has to know that first.
    var agree by remember { mutableStateOf<(() -> Unit)?>(null) }
    val service = Ears.online(recognition.active)
    val writer = remember(recognition, state) { ears.writer() }
    val listener = Ears.online(writer)
    var agreeAll by remember { mutableStateOf(false) }
    val withMicrophone = { action: () -> Unit ->
        val go = { wanted = action; ask.launch(Manifest.permission.RECORD_AUDIO) }
        if (service != null && service !in settings.agreed) agree = go else go()
    }
    agree?.let { go ->
        AlertDialog(
            onDismissRequest = { agree = null },
            title = { Text(stringResource(R.string.ears_online_title, service.orEmpty())) }, text = { Text(stringResource(R.string.ears_online, service.orEmpty())) },
            confirmButton = { TextButton(onClick = { agree = null; service?.let(ears.preferences::agree); go() }) { Text(stringResource(R.string.ears_online_go)) } },
            dismissButton = { TextButton(onClick = { agree = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    val writeAlong = { withMicrophone { problem = ears.start(eyes = state.eyes, notes = true) } }
    if (agreeAll && listener != null) AlertDialog(
        onDismissRequest = { agreeAll = false },
        title = { Text(stringResource(R.string.ears_online_title, listener)) }, text = { Text(stringResource(R.string.ears_notes_online, listener)) },
        confirmButton = { TextButton(onClick = { agreeAll = false; ears.preferences.agree(Ears.everything(listener)); writeAlong() }) { Text(stringResource(R.string.ears_online_go)) } },
        dismissButton = { TextButton(onClick = { agreeAll = false }) { Text(stringResource(R.string.cancel)) } },
    )

    CollapsingSettingsScaffold(title = stringResource(R.string.ears_title), onBack = onBack) {
        SettingsGroupColumn {
            SettingsGroup(title = ears.name, items = buildList {
                if (service != null) add {
                    Row(Icons.Rounded.CloudUpload, stringResource(R.string.ears_online_title, service), stringResource(R.string.ears_online, service), color = MaterialTheme.colorScheme.error) {}
                }
                add {
                    Row(
                        Icons.Rounded.Hearing, stringResource(if (state.recording) R.string.ears_recording else if (state.on && !state.ears) R.string.ears_only_eyes else if (state.notes) R.string.ears_on_notes else if (state.on) R.string.ears_on else R.string.ears_off, ears.name),
                        stringResource(problem ?: state.problem ?: if (state.phase == EarsState.Phase.PAUSED) R.string.ears_paused_desc else R.string.ears_on_desc, ears.name),
                    ) {
                        TextButton(enabled = heard == null, onClick = {
                            if (state.on) ears.stop() else withMicrophone { problem = ears.start() }
                        }) { Text(stringResource(if (state.on) R.string.ears_stop else R.string.ears_start)) }
                    }
                }
                add {
                    Row(
                        Icons.Rounded.EditNote, stringResource(R.string.ears_notes), stringResource(R.string.ears_notes_desc, ears.name),
                    ) {
                        TextButton(enabled = heard == null, onClick = {
                            if (state.notes) problem = ears.start(eyes = state.eyes)
                            else if (listener != null && Ears.everything(listener) !in settings.agreed) agreeAll = true
                            else writeAlong()
                        }) { Text(stringResource(if (state.notes) R.string.ears_stop else R.string.ears_start)) }
                    }
                }
                add {
                    val known = settings.taught.name == ears.name
                    Row(
                        Icons.Rounded.RecordVoiceOver, stringResource(R.string.ears_teach),
                        heard?.let { stringResource(R.string.ears_teach_now, ears.name, it, Ears.TIMES) } ?: stringResource(if (known) R.string.ears_taught else R.string.ears_teach_desc, ears.name),
                    ) { TextButton(enabled = heard == null, onClick = { withMicrophone(teach) }) { Text(stringResource(if (known) R.string.ears_teach_again else R.string.ears_teach_start)) } }
                }
                settings.lastUse?.let { use -> add {
                    Row(Icons.Rounded.BatteryStd, stringResource(R.string.ears_battery), stringResource(R.string.ears_battery_desc, use.minutes, use.percent, use.percent * 60 / use.minutes)) {}
                } }
            })
            SettingsGroup(title = stringResource(R.string.ears_how), items = buildList {
                add { ModelItem(settings, status, ears.preferences) }
                if (settings.model.isEmpty() && status[LocalSpeechModels.ears.id] != LocalSpeechModelStatus.Installed) add {
                    val now = status[LocalSpeechModels.ears.id]
                    val size = formatSize(LocalSpeechModels.ears.totalBytes)
                    Row(Icons.Rounded.Download, LocalSpeechModels.ears.displayName, when (now) {
                        is LocalSpeechModelStatus.Downloading -> formatSize(now.downloaded) + " / " + size
                        is LocalSpeechModelStatus.Failed -> now.message
                        else -> size
                    }) {
                        if (now is LocalSpeechModelStatus.Downloading) TextButton(onClick = { models.cancel(LocalSpeechModels.ears) }) { Text(stringResource(R.string.cancel)) }
                        else TextButton(onClick = { models.download(LocalSpeechModels.ears, ModelDownloadSource.DEFAULT) }) { Text(stringResource(R.string.ears_download)) }
                    }
                }
                add {
                    SpeechDropdownItem(
                        title = stringResource(R.string.ears_strictness), description = stringResource(R.string.ears_strictness_desc), icon = Icons.Rounded.Tune,
                        selectedLabel = stringResource(settings.strictness.label), options = Strictness.entries.map { it.name to stringResource(it.label) },
                        selectedKey = settings.strictness.name, onSelect = { ears.preferences.strictness(Strictness.valueOf(it)) },
                    )
                }
                add {
                    val names = EarsPreferences.CHOICES.map { it.toString() to if (it == 0) stringResource(R.string.ears_until_stopped) else stringResource(R.string.ears_minutes, it) }
                    SpeechDropdownItem(
                        title = stringResource(R.string.ears_length), description = stringResource(R.string.ears_length_desc), icon = Icons.Rounded.Schedule,
                        selectedLabel = names.first { it.first == settings.minutes.toString() }.second, options = names,
                        selectedKey = settings.minutes.toString(), onSelect = { ears.preferences.minutes(it.toInt()) },
                    )
                }
                add {
                    SpeechDropdownItem(
                        title = stringResource(R.string.ears_locked), description = stringResource(R.string.ears_locked_desc), icon = Icons.Rounded.Lock,
                        selectedLabel = stringResource(settings.locked.label), options = WhileLocked.entries.map { it.name to stringResource(it.label) },
                        selectedKey = settings.locked.name, onSelect = { ears.preferences.locked(WhileLocked.valueOf(it)) },
                    )
                }
            })
            EarsMore(ears, settings, bin)
        }
        // Not true while everything is written down, and the page says so above.
        if (!state.notes) Text(
            stringResource(R.string.ears_note, ears.name), Modifier.padding(16.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
    }
}

/** The camera, recordings, and the devices that start it. */
@Composable
private fun EarsMore(ears: Ears, settings: EarsSettings, bin: Int) {
    val context = LocalContext.current
    var sees by remember { mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { sees = it }
    var choosing by remember { mutableStateOf(false) }
    val bluetooth = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { choosing = it }
    SettingsGroup(title = stringResource(R.string.ears_more), items = buildList {
        add {
            Row(Icons.Rounded.Visibility, stringResource(R.string.ears_eyes), stringResource(R.string.ears_eyes_desc, ears.name) + " " + stringResource(R.string.ears_eyes_note)) {
                if (!sees) TextButton(onClick = { camera.launch(Manifest.permission.CAMERA) }) { Text(stringResource(R.string.ears_eyes_allow)) }
            }
        }
        add { Row(Icons.Rounded.FiberManualRecord, stringResource(R.string.ears_record), stringResource(R.string.ears_record_desc, ears.name)) {} }
        if (bin > 0) add {
            Row(Icons.Rounded.RestoreFromTrash, stringResource(R.string.ears_bin), stringResource(R.string.ears_bin_desc)) {
                TextButton(onClick = ears::bringBack) { Text(stringResource(R.string.ears_bring_back)) }
            }
        }
        add {
            Row(
                Icons.Rounded.DirectionsCar, stringResource(R.string.ears_car),
                stringResource(R.string.ears_car_desc) + if (settings.cars.isEmpty()) "" else "\n" + settings.cars.values.joinToString(", "),
            ) {
                TextButton(onClick = { if (EarsCar.allowed(context)) choosing = true else bluetooth.launch(Manifest.permission.BLUETOOTH_CONNECT) }) { Text(stringResource(R.string.ears_car_choose)) }
            }
        }
    })
    if (choosing) {
        // One that is no longer paired can still be taken away.
        val devices = remember { (EarsCar.paired(context) + settings.cars.toList()).distinctBy { it.first } }
        AlertDialog(
            onDismissRequest = { choosing = false }, title = { Text(stringResource(R.string.ears_car)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (devices.isEmpty()) Text(stringResource(R.string.ears_car_none))
                    for ((address, name) in devices) {
                        val on = address in settings.cars
                        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox) { ears.preferences.car(address, name.takeIf { !on }) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(on, null)
                            Text(name, Modifier.padding(start = 12.dp))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosing = false }) { Text(stringResource(R.string.ok)) } },
        )
    }
}

private val WhileLocked.label: Int
    get() = when (this) {
        WhileLocked.NEVER -> R.string.ears_locked_never
        WhileLocked.ONCE -> R.string.ears_locked_once
        WhileLocked.ALWAYS -> R.string.ears_locked_always
    }

private val Strictness.label: Int
    get() = when (this) {
        Strictness.EASY -> R.string.ears_easy
        Strictness.NORMAL -> R.string.ears_normal
        Strictness.STRICT -> R.string.ears_strict
    }

/** The small model, or any speech model that is already on this phone. */
@Composable
private fun ModelItem(settings: EarsSettings, status: Map<String, LocalSpeechModelStatus>, preferences: EarsPreferences) {
    val small = stringResource(R.string.ears_model_small, LocalSpeechModels.ears.displayName)
    val helpers = LocalSpeechModels.helpers.map { it.id }
    val options = listOf("" to small) + status.filter { it.value == LocalSpeechModelStatus.Installed && it.key !in helpers }.keys
        .mapNotNull { id -> LocalSpeechModels.byId(id)?.let { id to it.displayName } }.sortedBy { it.second.lowercase() }
    SpeechDropdownItem(
        title = stringResource(R.string.ears_model), description = stringResource(R.string.ears_model_desc), icon = Icons.Rounded.Layers,
        selectedLabel = options.firstOrNull { it.first == settings.model }?.second ?: stringResource(R.string.assistant_model_gone), options = options,
        selectedKey = settings.model, onSelect = preferences::model,
    )
}

@Composable
private fun Row(icon: ImageVector, title: String, text: String, color: Color = MaterialTheme.colorScheme.primary, trailing: @Composable () -> Unit) = SettingsItem(
    headlineContent = { Text(title) }, supportingContent = { Text(text) },
    leadingContent = { Icon(icon, null, tint = color) }, trailingContent = trailing,
)
