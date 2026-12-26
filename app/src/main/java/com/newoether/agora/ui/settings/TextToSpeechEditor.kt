package com.newoether.agora.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Api
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Label
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.data.SpeechEngineType
import com.newoether.agora.data.TextToSpeechConfig
import com.newoether.agora.data.TtsProtocols
import com.newoether.agora.speech.LocalSpeechModelStatus
import com.newoether.agora.data.ModelDownloadSource
import com.newoether.agora.speech.LocalTtsModels
import com.newoether.agora.speech.SpeechLanguages
import com.newoether.agora.speech.SystemTtsVoiceOption
import com.newoether.agora.speech.TtsCloudPreset
import com.newoether.agora.speech.TtsCloudPresets
import com.newoether.agora.speech.TtsVoicePreset
import com.newoether.agora.ui.components.AgoraDropdownMenu
import com.newoether.agora.ui.components.AgoraDropdownMenuItem
import com.newoether.agora.ui.components.rememberUnsavedChangesBack
import com.newoether.agora.viewmodel.ChatViewModel

/** Everything editable on the page; compared with its start value to guard back navigation. */
private data class TtsDraft(
    val presetId: String,
    val baseUrl: String,
    val model: String,
    val useSavedKey: Boolean,
    val apiKey: String,
    val name: String,
    val voice: String,
    val language: String,
    val speed: Float,
    val downloadSource: String,
)

private fun savedKeyForTts(viewModel: ChatViewModel, preset: TtsCloudPreset): String? {
    val provider = preset.savedKeyProvider ?: return null
    return viewModel.settings.apiKeys.value
        .firstOrNull { it.provider.equals(provider, ignoreCase = true) }
        ?.key?.takeIf { it.isNotBlank() }
}

/**
 * Full-page editor for one TTS synthesizer. Cloud entries configure a vendor preset, endpoint,
 * API key, model and voice; local entries pick and download an ONNX voice model; system entries
 * pick an installed Android TTS voice, language hint and playback speed.
 */
@Composable
internal fun TextToSpeechEditor(
    initial: TextToSpeechConfig,
    isNew: Boolean,
    viewModel: ChatViewModel,
    onBack: () -> Unit,
) {
    val isCloud = initial.type == SpeechEngineType.CLOUD
    val isLocal = initial.type == SpeechEngineType.LOCAL
    val isSystem = initial.type == SpeechEngineType.SYSTEM
    val start = remember(initial.id) {
        val preset = TtsCloudPresets.byId(initial.presetId)
        val saved = savedKeyForTts(viewModel, preset)
        val local = if (isLocal) LocalTtsModels.byId(initial.presetId) ?: LocalTtsModels.all.first() else null
        TtsDraft(
            presetId = local?.id ?: preset.id,
            baseUrl = initial.baseUrl,
            model = initial.model,
            useSavedKey = saved != null && (isNew || initial.apiKey == saved),
            apiKey = initial.apiKey,
            name = initial.name,
            voice = initial.voice.ifBlank { local?.defaultVoiceId.orEmpty() },
            language = initial.language,
            speed = initial.speed,
            downloadSource = ModelDownloadSource.fromId(initial.downloadSource).id,
        )
    }
    var draft by remember(initial.id) { mutableStateOf(start) }
    var systemVoices by remember(initial.id) { mutableStateOf<List<SystemTtsVoiceOption>>(emptyList()) }
    val voiceApps = remember(initial.id) { if (isSystem) viewModel.speechOutput.systemEngine.apps() else emptyList() }
    if (isSystem) {
        LaunchedEffect(initial.id, draft.model) {
            systemVoices = viewModel.speechOutput.listSystemVoices(draft.model)
        }
    }

    val preset = TtsCloudPresets.byId(draft.presetId)
    val ownProviders = rememberOwnSpeechProviders(viewModel)
    val voices = remember(preset, draft.model) { preset.voicesFor(draft.model) }
    val localModel = if (isLocal) LocalTtsModels.byId(draft.presetId) ?: LocalTtsModels.all.first() else null
    val localStatuses by viewModel.speechOutput.localModels.status.collectAsState()
    val localInstalled = localModel != null && localStatuses[localModel.id] == LocalSpeechModelStatus.Installed
    val showLanguage = isSystem || (isCloud && preset.supportsLanguageHint) || (localModel?.languages?.isNotEmpty() == true)
    val showSpeed = !isCloud || preset.protocol == TtsProtocols.OPENAI || preset.protocol == TtsProtocols.ELEVENLABS || preset.protocol == TtsProtocols.CHUTES
    val savedKey = remember(draft.presetId) { savedKeyForTts(viewModel, preset) }
    val usingSavedKey = savedKey != null && draft.useSavedKey
    val effectiveKey = if (usingSavedKey) savedKey!! else draft.apiKey.trim()
    val systemName = stringResource(R.string.tts_type_system)
    val defaultName = when {
        isCloud -> preset.configName ?: draft.model.trim().ifBlank { preset.displayName }
        localModel != null -> localModel.displayName
        else -> voiceApps.firstOrNull { it.first == draft.model }?.second ?: systemName
    }
    val canSave = when {
        isCloud -> draft.baseUrl.isNotBlank() && draft.model.isNotBlank() &&
            (!preset.keyRequired || effectiveKey.isNotBlank())
        isLocal -> localInstalled
        else -> true
    }

    val guardedBack = rememberUnsavedChangesBack(hasUnsavedChanges = draft != start, onBack = onBack)

    fun buildConfig(): TextToSpeechConfig = initial.copy(
        name = draft.name.trim().ifBlank { defaultName },
        protocol = if (isCloud) preset.protocol else TtsProtocols.OPENAI,
        presetId = when {
            isCloud -> preset.id
            localModel != null -> localModel.id
            else -> ""
        },
        baseUrl = if (isCloud) draft.baseUrl.trim() else "",
        model = when {
            isCloud -> draft.model.trim()
            localModel != null -> localModel.displayName
            else -> draft.model
        },
        apiKey = if (isCloud) effectiveKey else "",
        voice = draft.voice.trim(),
        language = if (showLanguage) draft.language else "",
        speed = if (showSpeed) draft.speed else 1.0f,
        downloadSource = if (isLocal) draft.downloadSource else "",
    )

    fun save() {
        if (!canSave) return
        viewModel.speechOutput.upsert(buildConfig())
        onBack()
    }

    CollapsingSettingsScaffold(
        title = stringResource(if (isNew) R.string.tts_add else R.string.tts_edit),
        onBack = guardedBack,
        scrollState = rememberSettingsScrollState(),
        actions = {
            IconButton(onClick = ::save, enabled = canSave) {
                Icon(Icons.Rounded.Save, stringResource(R.string.save))
            }
        },
    ) {
        SettingsGroupColumn {
            if (localModel != null) {
                LocalTtsModelGroup(
                    store = viewModel.speechOutput.localModels,
                    model = localModel,
                    source = ModelDownloadSource.fromId(draft.downloadSource),
                    onModelChange = { next ->
                        draft = draft.copy(
                            presetId = next.id,
                            voice = next.defaultVoiceId,
                            language = draft.language.takeIf { it in next.languages }.orEmpty(),
                        )
                    },
                    onSourceChange = { draft = draft.copy(downloadSource = it.id) },
                )
            }
            if (isCloud) {
                SettingsGroup(
                    title = stringResource(R.string.speech_connection),
                    items = buildList {
                        add {
                            val customLabel = stringResource(R.string.speech_preset_custom)
                            val own = ownProviders.takeIf { preset.custom }?.firstOrNull { it.url == draft.baseUrl.trim().trimEnd('/') }
                            SpeechDropdownItem(
                                title = stringResource(R.string.speech_provider),
                                description = stringResource(R.string.speech_provider_desc),
                                icon = Icons.Rounded.Api,
                                selectedLabel = own?.name ?: if (preset.custom) customLabel else preset.displayName,
                                options = TtsCloudPresets.all.map { p ->
                                    p.id to (if (p.custom) customLabel else p.displayName)
                                } + ownProviders.map { it.id to it.name },
                                selectedKey = own?.id ?: preset.id,
                                onSelect = { id ->
                                    val mine = ownProviders.firstOrNull { it.id == id }
                                    if (mine != null) {
                                        draft = draft.copy(presetId = TtsCloudPresets.CUSTOM_ID, baseUrl = mine.url, apiKey = mine.key, useSavedKey = false)
                                    } else if (id != draft.presetId || own != null) {
                                        val next = TtsCloudPresets.byId(id)
                                        draft = draft.copy(
                                            presetId = next.id,
                                            baseUrl = next.baseUrl,
                                            model = next.defaultModel,
                                            voice = next.defaultVoice,
                                            useSavedKey = true,
                                            apiKey = "",
                                        )
                                    }
                                },
                            )
                        }
                        add {
                            SettingsIconContent(icon = Icons.Rounded.Link) {
                                McpLabeledField(
                                    label = stringResource(R.string.speech_base_url),
                                    value = draft.baseUrl,
                                    onValueChange = { draft = draft.copy(baseUrl = it) },
                                    keyboardType = KeyboardType.Uri,
                                    placeholder = "https://api.example.com/v1",
                                )
                            }
                        }
                        if (savedKey != null) {
                            add {
                                SettingsItem(
                                    headlineContent = {
                                        Text(stringResource(R.string.embedding_use_saved_key, preset.savedKeyProvider.orEmpty()))
                                    },
                                    supportingContent = { Text(stringResource(R.string.speech_use_saved_key_desc)) },
                                    leadingContent = {
                                        Icon(Icons.Rounded.VpnKey, null, tint = MaterialTheme.colorScheme.primary)
                                    },
                                    trailingContent = {
                                        Switch(
                                            checked = draft.useSavedKey,
                                            onCheckedChange = { draft = draft.copy(useSavedKey = it) },
                                        )
                                    },
                                    modifier = Modifier.clickable { draft = draft.copy(useSavedKey = !draft.useSavedKey) },
                                )
                            }
                        }
                        if (!usingSavedKey) {
                            add {
                                SettingsIconContent(icon = Icons.Rounded.VpnKey) {
                                    McpLabeledField(
                                        label = stringResource(R.string.embedding_api_key),
                                        value = draft.apiKey,
                                        onValueChange = { draft = draft.copy(apiKey = it) },
                                        password = true,
                                        placeholder = stringResource(R.string.embedding_api_key_hint),
                                    )
                                }
                            }
                        }
                        add {
                            SettingsIconContent(icon = Icons.Rounded.Tag) {
                                var modelMenu by remember { mutableStateOf(false) }
                                McpLabeledField(
                                    label = stringResource(R.string.model_id_label),
                                    value = draft.model,
                                    onValueChange = { draft = draft.copy(model = it) },
                                    placeholder = preset.defaultModel.ifBlank { "gpt-4o-mini-tts" },
                                    trailingContent = if (preset.models.size > 1) {
                                        {
                                            Box {
                                                IconButton(onClick = { modelMenu = true }) {
                                                    Icon(Icons.Rounded.ArrowDropDown, stringResource(R.string.speech_model_presets))
                                                }
                                                AgoraDropdownMenu(
                                                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                                    tonalElevation = 16.dp,
                                                    expanded = modelMenu,
                                                    onDismissRequest = { modelMenu = false },
                                                ) {
                                                    preset.models.forEach { model ->
                                                        AgoraDropdownMenuItem(
                                                            text = { Text(model) },
                                                            onClick = {
                                                                // The voice of one model is unknown to the next one.
                                                                val next = preset.voicesFor(model)
                                                                draft = draft.copy(model = model, voice = draft.voice.takeIf { v -> next.any { it.id == v } } ?: next.firstOrNull()?.id.orEmpty())
                                                                modelMenu = false
                                                            },
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    } else {
                                        null
                                    },
                                )
                            }
                        }
                    },
                )
            }
            SettingsGroup(
                title = stringResource(R.string.tts_options),
                items = buildList {
                    when {
                        isCloud -> add {
                            CloudVoiceItem(buildConfig(), voices, draft.voice, onSelect = { draft = draft.copy(voice = it) })
                        }
                        localModel != null && localModel.voices.size > 1 -> add {
                            VoiceItem(localModel.voices.map { TtsVoicePreset(it.id, it.label) }, draft.voice, onSelect = { draft = draft.copy(voice = it) })
                        }
                        isSystem -> {
                            add {
                                val usual = stringResource(R.string.voice_app_default)
                                SpeechDropdownItem(
                                    title = stringResource(R.string.voice_app),
                                    description = stringResource(R.string.voice_app_info),
                                    icon = Icons.Rounded.Apps,
                                    selectedLabel = voiceApps.firstOrNull { it.first == draft.model }?.second ?: usual,
                                    options = listOf("" to usual) + voiceApps,
                                    selectedKey = draft.model,
                                    onSelect = { if (it != draft.model) draft = draft.copy(model = it, voice = "") },
                                )
                            }
                            add {
                                val defaultLabel = stringResource(R.string.tts_voice_system_default)
                                VoiceItem(
                                    listOf(TtsVoicePreset("", defaultLabel)) + systemVoices.map { TtsVoicePreset(it.id, it.label) },
                                    draft.voice, onSelect = { draft = draft.copy(voice = it) },
                                )
                            }
                        }
                    }
                    if (showSpeed) add {
                        SpeechDropdownItem(
                            title = stringResource(R.string.tts_speed),
                            description = stringResource(R.string.tts_speed_desc),
                            icon = Icons.Rounded.Speed,
                            selectedLabel = TtsCloudPresets.formatSpeed(draft.speed),
                            options = TtsCloudPresets.speedOptions.map { it.toString() to TtsCloudPresets.formatSpeed(it) },
                            selectedKey = draft.speed.toString(),
                            onSelect = { draft = draft.copy(speed = it.toFloatOrNull() ?: 1.0f) },
                        )
                    }
                    if (showLanguage) add {
                        val autoLabel = stringResource(R.string.speech_language_auto)
                        val choices = localModel?.let { m -> SpeechLanguages.choices.filter { it.first in m.languages } }
                            ?: SpeechLanguages.choices
                        val options = listOf("" to autoLabel) + choices
                        val current = options.firstOrNull { it.first == draft.language }?.second ?: draft.language
                        SpeechDropdownItem(
                            title = stringResource(R.string.speech_language),
                            description = stringResource(R.string.tts_language_desc),
                            icon = Icons.Rounded.Translate,
                            selectedLabel = current,
                            options = options,
                            selectedKey = draft.language,
                            onSelect = { draft = draft.copy(language = it) },
                        )
                    }
                    add {
                        SettingsIconContent(icon = Icons.Rounded.Label) {
                            McpLabeledField(
                                label = stringResource(R.string.model_name_label),
                                value = draft.name,
                                onValueChange = { draft = draft.copy(name = it) },
                                placeholder = defaultName.ifBlank { null },
                            )
                        }
                    }
                    add {
                        TtsTestSettingsItem(
                            viewModel = viewModel,
                            config = buildConfig(),
                            previewId = "tts_editor_test_${initial.id}",
                            enabled = canSave,
                        )
                    }
                },
            )
        }
    }
}
