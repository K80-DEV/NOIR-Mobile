package com.newoether.agora.ui.meeting

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.ui.components.SecretVisibilityToggle
import com.newoether.agora.ui.components.rememberSecretVisible
import com.newoether.agora.ui.components.secretVisualTransformation
import com.newoether.agora.data.ModelDownloadSource
import com.newoether.agora.data.SpeechEngineType
import com.newoether.agora.data.SpeechInputDevices
import com.newoether.agora.data.SpeechRecognitionConfig
import com.newoether.agora.meeting.Cleanup
import com.newoether.agora.meeting.KnownVoice
import com.newoether.agora.meeting.MeetingChoices
import com.newoether.agora.meeting.Meetings
import com.newoether.agora.meeting.ServiceChoice
import com.newoether.agora.meeting.VoicesBy
import com.newoether.agora.meeting.clock
import com.newoether.agora.speech.LocalSpeechModel
import com.newoether.agora.speech.LocalSpeechModelStatus
import com.newoether.agora.speech.LocalSpeechModels
import com.newoether.agora.speech.SpeechCloudPresets
import com.newoether.agora.speech.SpeechHardware
import com.newoether.agora.speech.SpeechProcessor
import com.newoether.agora.speech.formatSize
import com.newoether.agora.ui.components.AgoraDropdownMenu
import com.newoether.agora.ui.components.AgoraDropdownMenuItem
import com.newoether.agora.ui.group.Choice
import com.newoether.agora.ui.group.Hint
import com.newoether.agora.ui.group.SwitchItem
import com.newoether.agora.ui.settings.CollapsingSettingsScaffold
import com.newoether.agora.ui.settings.SettingsGroup
import com.newoether.agora.ui.settings.SettingsGroupColumn
import com.newoether.agora.ui.settings.SettingsItem
import kotlinx.coroutines.launch

/** What writes meetings down, who tells the voices apart, what it runs on, and which voices NOIR knows. */
@Composable
internal fun MeetingOptionsPage(meetings: Meetings, tools: MeetingTools, onBack: () -> Unit) {
    val options by meetings.options.collectAsState()
    val settings by tools.settings.collectAsState()
    val status by meetings.models.status.collectAsState()
    val voices by meetings.book.voices.collectAsState()
    val current = remember(options, settings) { meetings.recognizer(options, settings) }
    val language = LocalConfiguration.current.locales[0].language
    val locals = remember(language) { MeetingChoices.local(language, tools.tensor()) }
    val scope = rememberCoroutineScope()
    var service by remember { mutableStateOf<ServiceChoice?>(null) }
    var own by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<KnownVoice?>(null) }
    var clouds by rememberSaveable { mutableStateOf(false) }

    /** One entry for each service or model, no matter how often it is chosen. It is the same list as for voice input. */
    fun use(config: SpeechRecognitionConfig) {
        val old = settings.configs.find { it.type == config.type && it.presetId == config.presetId && it.model == config.model && it.baseUrl == config.baseUrl }
        val saved = old?.copy(apiKey = config.apiKey.ifBlank { old.apiKey }) ?: config
        tools.saveRecognizer(saved)
        meetings.change { it.copy(recognizer = saved.id) }
    }
    fun download(model: LocalSpeechModel) = meetings.models.download(model, ModelDownloadSource.DEFAULT)

    CollapsingSettingsScaffold(title = stringResource(R.string.meeting_options), onBack = onBack) {
        SettingsGroupColumn {
            val others = settings.configs.filter { it.type != SpeechEngineType.SYSTEM }
            if (others.isNotEmpty()) SettingsGroup(title = stringResource(R.string.meeting_writes), items = others.map { config -> {
                SettingsItem(
                    headlineContent = { Text(config.name) },
                    supportingContent = { Text(stringResource(if (config.type == SpeechEngineType.LOCAL) R.string.meeting_on_phone_short else R.string.meeting_leaves_phone)) },
                    trailingContent = { RadioButton(config.id == current?.id, { meetings.change { it.copy(recognizer = config.id) } }) },
                    modifier = Modifier.clickable { meetings.change { it.copy(recognizer = config.id) } },
                )
            } })

            SettingsGroup(title = stringResource(R.string.meeting_on_phone), items = locals.mapIndexed { index, model -> {
                ModelRow(
                    model, status[model.id] ?: LocalSpeechModelStatus.Missing, recommended = index == 0, icon = Icons.Rounded.PhoneAndroid,
                    note = stringResource(localNote(model)), chosen = current?.type == SpeechEngineType.LOCAL && current.presetId == model.id,
                    onUse = { use(MeetingChoices.local(model)) }, onDownload = { model.liteRt?.let(meetings.models::remember); download(model) },
                    onCancel = { meetings.models.cancel(model) }, onDelete = null,
                )
            } })

            SettingsGroup(title = stringResource(R.string.meeting_online), items = buildList {
                val shown = if (clouds) MeetingChoices.cloud else MeetingChoices.cloud.take(3)
                shown.forEach { choice -> add { ServiceRow(choice, tools.savedKey(choice.preset.savedKeyProvider.orEmpty()) != null, current) { service = choice } } }
                add {
                    SettingsItem(
                        headlineContent = { Text(stringResource(if (clouds) R.string.meeting_fewer else R.string.meeting_all_services)) },
                        leadingContent = { Icon(if (clouds) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = MaterialTheme.colorScheme.primary) },
                        modifier = Modifier.clickable { clouds = !clouds },
                    )
                }
                add { Entry(Icons.Rounded.Dns, R.string.meeting_own_server, stringResource(R.string.meeting_own_server_desc)) { own = true } }
            })

            SettingsGroup(title = stringResource(R.string.meeting_voices), items = buildList {
                add { Choice(R.string.meeting_voices_auto, R.string.meeting_voices_auto_desc, options.voices == VoicesBy.AUTO) { meetings.change { it.copy(voices = VoicesBy.AUTO) } } }
                add { Choice(R.string.meeting_voices_phone, R.string.meeting_voices_phone_desc, options.voices == VoicesBy.PHONE) { meetings.change { it.copy(voices = VoicesBy.PHONE) } } }
                add { Choice(R.string.meeting_voices_off, R.string.meeting_voices_off_desc, options.voices == VoicesBy.NOBODY) { meetings.change { it.copy(voices = VoicesBy.NOBODY) } } }
                if (options.voices != VoicesBy.NOBODY) add {
                    val model = LocalSpeechModels.voices
                    ModelRow(model, status[model.id] ?: LocalSpeechModelStatus.Missing, recommended = false, icon = Icons.Rounded.Download, note = stringResource(R.string.meeting_voices_model), chosen = null,
                        onUse = {}, onDownload = { download(model) }, onCancel = { meetings.models.cancel(model) }, onDelete = { scope.launch { meetings.models.delete(model) } })
                }
            })

            SettingsGroup(title = stringResource(R.string.meeting_sound), items = listOf(
                { PickItem(R.string.speech_input_device, R.string.meeting_microphone_desc, settings.inputDevice, microphones, { stringResource(microphone(it)) }, tools.microphone) },
                {
                    SwitchItem(R.string.meeting_clean, R.string.meeting_clean_desc, options.clean) { on ->
                        meetings.change { it.copy(clean = on) }
                        if (on && !meetings.models.isInstalled(LocalSpeechModels.noise)) download(LocalSpeechModels.noise)
                    }
                },
                { SwitchItem(R.string.meeting_keep, R.string.meeting_keep_desc, options.keepSound) { on -> meetings.change { it.copy(keepSound = on) } } },
                { SwitchItem(R.string.meeting_follow, R.string.meeting_follow_desc, options.live) { on -> meetings.change { it.copy(live = on) } } },
                { SwitchItem(R.string.meeting_at_once, R.string.meeting_at_once_desc, options.atOnce) { on -> meetings.change { it.copy(atOnce = on) } } },
            ))
            (status[LocalSpeechModels.noise.id] as? LocalSpeechModelStatus.Failed)?.takeIf { options.clean }?.let { Hint(it.message) }

            val words by meetings.words.collectAsState()
            SettingsGroup(title = stringResource(R.string.meeting_words), items = buildList {
                add { SwitchItem(R.string.meeting_learn, R.string.meeting_learn_desc, options.learn) { on -> meetings.change { it.copy(learn = on) } } }
                words.asReversed().forEach { word -> add {
                    SettingsItem(
                        headlineContent = { Text(word.right) }, supportingContent = { Text(stringResource(R.string.meeting_instead_of, word.wrong)) },
                        trailingContent = { IconButton(onClick = { meetings.forgetWord(word) }) { Icon(Icons.Rounded.Delete, stringResource(R.string.meeting_forget_word, word.right)) } },
                    )
                } }
            })

            CleanupGroup(meetings, options.cleanup)

            ProcessorGroup()

            if (voices.isNotEmpty()) SettingsGroup(title = stringResource(R.string.meeting_known), items = voices.map { voice -> {
                SettingsItem(
                    headlineContent = { Text(voice.name) }, supportingContent = { Text(stringResource(R.string.meeting_known_from, clock(voice.heardMs))) },
                    trailingContent = { IconButton(onClick = { meetings.book.forget(voice.id) }) { Icon(Icons.Rounded.Delete, stringResource(R.string.meeting_forget, voice.name)) } },
                    modifier = Modifier.clickable { renaming = voice },
                )
            } })
            Hint(stringResource(R.string.meeting_known_hint))
        }
    }
    service?.let { choice -> ServiceDialog(choice, tools.savedKey(choice.preset.savedKeyProvider.orEmpty()), settings.configs.find { it.presetId == choice.preset.id }?.apiKey.orEmpty(), onDone = { service = null }, onUse = ::use) }
    if (own) OwnServerDialog(settings.configs.find { it.presetId == SpeechCloudPresets.CUSTOM_ID && it.type == SpeechEngineType.CLOUD }, onDone = { own = false }, onUse = ::use)
    renaming?.let { voice ->
        var name by remember(voice.id) { mutableStateOf(voice.name) }
        AlertDialog(
            onDismissRequest = { renaming = null }, title = { Text(stringResource(R.string.meeting_name)) },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { meetings.book.rename(voice.id, name); renaming = null }) { Text(stringResource(R.string.save)) } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

private val microphones = listOf(SpeechInputDevices.AUTO, SpeechInputDevices.BUILTIN, SpeechInputDevices.HEADSET)

private fun microphone(device: String): Int = when (device) {
    SpeechInputDevices.BUILTIN -> R.string.speech_input_device_builtin
    SpeechInputDevices.HEADSET -> R.string.speech_input_device_headset
    else -> R.string.speech_input_device_auto
}

private fun localNote(model: LocalSpeechModel): Int = when {
    model.liteRt?.tensor != null -> R.string.meeting_model_tpu
    model.liteRt != null -> R.string.meeting_model_gpu
    model.id.startsWith("parakeet") -> R.string.meeting_model_parakeet
    model.id.startsWith("sense-voice") -> R.string.meeting_model_sense
    else -> R.string.meeting_model_qwen
}

@Composable
private fun ModelRow(
    model: LocalSpeechModel, status: LocalSpeechModelStatus, recommended: Boolean, icon: ImageVector, note: String, chosen: Boolean?,
    onUse: () -> Unit, onDownload: () -> Unit, onCancel: () -> Unit, onDelete: (() -> Unit)?,
) {
    val installed = status == LocalSpeechModelStatus.Installed
    val busy = status is LocalSpeechModelStatus.Downloading || status == LocalSpeechModelStatus.Verifying
    SettingsItem(
        // The same model exists in two formats.
        headlineContent = { Text(model.displayName + if (model.liteRt == null) "" else if (model.liteRt.tensor != null) " (TPU)" else " (GPU)") },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (recommended) Recommended()
                Text(note)
                when (status) {
                    is LocalSpeechModelStatus.Downloading -> LinearProgressIndicator({ (status.downloaded.toFloat() / maxOf(1, status.total)).coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(top = 4.dp))
                    LocalSpeechModelStatus.Verifying -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
                    is LocalSpeechModelStatus.Failed -> Text(status.message, color = MaterialTheme.colorScheme.error)
                    LocalSpeechModelStatus.Installed -> Text(stringResource(R.string.speech_model_installed), color = MaterialTheme.colorScheme.primary)
                    LocalSpeechModelStatus.Missing -> Text(stringResource(R.string.meeting_download, formatSize(model.totalBytes), ModelDownloadSource.DEFAULT.label))
                }
            }
        },
        leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
        trailingContent = when {
            busy -> { { IconButton(onClick = onCancel) { Icon(Icons.Rounded.Close, stringResource(R.string.cancel)) } } }
            !installed -> { { IconButton(onClick = onDownload) { Icon(Icons.Rounded.Download, stringResource(R.string.meeting_get, model.displayName)) } } }
            chosen != null -> { { RadioButton(chosen, onUse) } }
            onDelete != null -> { { IconButton(onClick = onDelete) { Icon(Icons.Rounded.Delete, stringResource(R.string.delete)) } } }
            else -> null
        },
        modifier = Modifier.clickable(enabled = !busy) { if (installed) onUse() else onDownload() },
    )
}

@Composable
private fun Recommended() = Text(stringResource(R.string.meeting_recommended), color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.labelMedium)

@Composable
private fun ServiceRow(choice: ServiceChoice, hasKey: Boolean, current: SpeechRecognitionConfig?, onOpen: () -> Unit) = SettingsItem(
    headlineContent = { Text(choice.preset.displayName) },
    supportingContent = {
        Column {
            Text(stringResource(R.string.meeting_recommended_model, choice.recommended))
            Text(stringResource(if (choice.tellsVoicesApart(choice.recommended)) R.string.meeting_service_voices else R.string.meeting_phone_voices))
            if (hasKey) Text(stringResource(R.string.meeting_key_there), color = MaterialTheme.colorScheme.primary)
        }
    },
    leadingContent = { Icon(Icons.Rounded.Cloud, null, tint = MaterialTheme.colorScheme.primary) },
    trailingContent = { RadioButton(current?.type == SpeechEngineType.CLOUD && current.presetId == choice.preset.id, onOpen) },
    modifier = Modifier.clickable(onClick = onOpen),
)

@Composable
private fun ServiceDialog(choice: ServiceChoice, savedKey: String?, usedKey: String, onDone: () -> Unit, onUse: (SpeechRecognitionConfig) -> Unit) {
    var model by remember { mutableStateOf(choice.recommended) }
    var key by remember { mutableStateOf("") }
    var shown by rememberSecretVisible()
    val ready = usedKey.ifBlank { savedKey.orEmpty() }
    AlertDialog(
        onDismissRequest = onDone, title = { Text(choice.preset.displayName) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.meeting_service_warning, choice.preset.displayName))
                choice.models.forEach { name ->
                    SettingsItem(
                        headlineContent = { Text(name) },
                        supportingContent = {
                            Column {
                                if (name == choice.recommended) Recommended()
                                Text(stringResource(if (choice.tellsVoicesApart(name)) R.string.meeting_service_voices else R.string.meeting_phone_voices))
                                if (name.endsWith("-diarize")) Text(stringResource(R.string.meeting_ends_soon))
                            }
                        },
                        trailingContent = { RadioButton(name == model, { model = name }) }, startPadding = 0.dp, endPadding = 0.dp, modifier = Modifier.clickable { model = name },
                    )
                }
                OutlinedTextField(key, { key = it.trim() }, label = { Text(stringResource(if (ready.isEmpty()) R.string.meeting_key else R.string.meeting_other_key)) }, singleLine = true,
                    visualTransformation = secretVisualTransformation(shown), trailingIcon = { SecretVisibilityToggle(shown) { shown = !shown } }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton(enabled = key.isNotEmpty() || ready.isNotEmpty(), onClick = { onUse(choice.config(model, key.ifEmpty { ready })); onDone() }) { Text(stringResource(R.string.meeting_use)) } },
        dismissButton = { TextButton(onClick = onDone) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun OwnServerDialog(old: SpeechRecognitionConfig?, onDone: () -> Unit, onUse: (SpeechRecognitionConfig) -> Unit) {
    var url by remember { mutableStateOf(old?.baseUrl.orEmpty()) }
    var model by remember { mutableStateOf(old?.model.orEmpty()) }
    var key by remember { mutableStateOf("") }
    var shown by rememberSecretVisible()
    AlertDialog(
        onDismissRequest = onDone, title = { Text(stringResource(R.string.meeting_own_server)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.meeting_own_server_long))
                OutlinedTextField(url, { url = it }, label = { Text(stringResource(R.string.meeting_address)) }, placeholder = { Text("https://192.168.1.10:8000/v1") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(model, { model = it }, label = { Text(stringResource(R.string.meeting_model)) }, placeholder = { Text("whisper-1") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(key, { key = it.trim() }, label = { Text(stringResource(R.string.meeting_key_optional)) }, singleLine = true, visualTransformation = secretVisualTransformation(shown), trailingIcon = { SecretVisibilityToggle(shown) { shown = !shown } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(enabled = Regex("https?://[^\\s/]+.*").matches(url.trim()), onClick = { onUse(MeetingChoices.ownServer(url, model, key)); onDone() }) { Text(stringResource(R.string.meeting_use)) }
        },
        dismissButton = { TextButton(onClick = onDone) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Asks before a new rule deletes something that is already there. */
@Composable
private fun CleanupGroup(meetings: Meetings, rule: Cleanup) {
    var wanted by remember { mutableStateOf<Cleanup?>(null) }
    fun choose(next: Cleanup) { if (meetings.overdue(next).isEmpty()) meetings.change { it.copy(cleanup = next) } else wanted = next }
    SettingsGroup(title = stringResource(R.string.meeting_cleanup), items = buildList {
        add { PickItem(R.string.meeting_cleanup_newest, R.string.meeting_cleanup_newest_desc, rule.newest, Cleanup.COUNTS, { if (it == 0) stringResource(R.string.meeting_cleanup_all) else it.toString() }) { choose(rule.copy(newest = it)) } }
        add { PickItem(R.string.meeting_cleanup_age, R.string.meeting_cleanup_age_desc, rule.days, Cleanup.DAYS, { days(it) }) { choose(rule.copy(days = it)) } }
        if (rule.on) add { SwitchItem(R.string.meeting_cleanup_texts, R.string.meeting_cleanup_texts_desc, rule.texts) { choose(rule.copy(texts = it)) } }
    })
    wanted?.let { next ->
        val count = meetings.overdue(next).size
        AlertDialog(
            onDismissRequest = { wanted = null }, title = { Text(stringResource(R.string.meeting_cleanup)) },
            text = { Text(pluralStringResource(if (next.texts) R.plurals.meeting_cleanup_ask_all else R.plurals.meeting_cleanup_ask_sound, count, count)) },
            confirmButton = { TextButton(onClick = { wanted = null; meetings.change { it.copy(cleanup = next) }; meetings.cleanUp() }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { wanted = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun days(days: Int): String = when {
    days == 0 -> stringResource(R.string.meeting_cleanup_never_short)
    days >= 30 && days != 365 -> pluralStringResource(R.plurals.meeting_months, days / 30, days / 30)
    days == 365 -> pluralStringResource(R.plurals.meeting_months, 12, 12)
    else -> pluralStringResource(R.plurals.meeting_days, days, days)
}

@Composable
private fun <T> PickItem(title: Int, desc: Int, value: T, choices: List<T>, label: @Composable (T) -> String, onChoose: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        SettingsItem(
            headlineContent = { Text(stringResource(title)) }, supportingContent = { Text(stringResource(desc)) },
            trailingContent = { Text(label(value), color = MaterialTheme.colorScheme.primary) }, modifier = Modifier.clickable { open = true },
        )
        AgoraDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { one -> AgoraDropdownMenuItem(text = { Text(label(one)) }, onClick = { open = false; onChoose(one) }) }
        }
    }
}

@Composable
private fun ProcessorGroup() {
    val state by SpeechHardware.state.collectAsState()
    var open by remember { mutableStateOf(false) }
    SettingsGroup(title = stringResource(R.string.hw_title), items = buildList {
        add {
            Box {
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.meeting_processor)) },
                    supportingContent = { Text(stringResource(if (state.choice == null) R.string.meeting_processor_auto else R.string.meeting_processor_fixed)) },
                    trailingContent = { Text(state.choice?.label ?: stringResource(R.string.hw_auto), color = MaterialTheme.colorScheme.primary) },
                    modifier = Modifier.clickable { open = true },
                )
                AgoraDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    AgoraDropdownMenuItem(text = { Text(stringResource(R.string.hw_auto)) }, onClick = { SpeechHardware.choose(null); open = false })
                    // The TPU has files of its own, which run nowhere else.
                    SpeechProcessor.entries.filter { it != SpeechProcessor.TPU }.forEach { one -> AgoraDropdownMenuItem(text = { Text(one.label) }, onClick = { SpeechHardware.choose(one); open = false }) }
                }
            }
        }
        if (state.best.isNotEmpty() || state.crashed.isNotEmpty()) add {
            val names = (LocalSpeechModels.all + LocalSpeechModels.helpers).associate { it.id to it.displayName }
            SettingsItem(
                headlineContent = { Text(stringResource(R.string.meeting_measured)) },
                supportingContent = {
                    Text((state.best.map { (id, processor) -> (LocalSpeechModels.byId(id)?.displayName ?: names[id] ?: id) + ": " + processor.label } +
                        state.crashed.map { stringResource(R.string.meeting_crashed, SpeechProcessor.entries.find { one -> it.endsWith(" " + one.name) }?.label.orEmpty()) }.distinct()).joinToString("\n"))
                },
                trailingContent = { TextButton(onClick = SpeechHardware::forget) { Text(stringResource(R.string.meeting_measure_again)) } },
            )
        }
    })
}
