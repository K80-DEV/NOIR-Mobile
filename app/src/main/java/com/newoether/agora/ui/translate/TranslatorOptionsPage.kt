package com.newoether.agora.ui.translate

import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.HeadsetMic
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.newoether.agora.R
import com.newoether.agora.data.SpeechEngineType
import com.newoether.agora.data.SpeechInputDevices
import com.newoether.agora.translate.earFor
import com.newoether.agora.ui.group.Hint
import com.newoether.agora.ui.group.SwitchItem
import com.newoether.agora.ui.meeting.Entry
import com.newoether.agora.ui.settings.CollapsingSettingsScaffold
import com.newoether.agora.ui.settings.SettingsGroup
import com.newoether.agora.ui.settings.SettingsGroupColumn
import com.newoether.agora.ui.settings.SettingsItem
import com.newoether.agora.ui.settings.SpeakerItem
import com.newoether.agora.ui.settings.SpeechDropdownItem
import com.newoether.agora.ui.tasks.ModelPickerDialog
import com.newoether.agora.data.modelAliasDisplayName

@Composable
internal fun TranslatorOptionsPage(tools: TranslatorTools, onBack: () -> Unit) {
    val options by tools.options.collectAsState()
    val hearing by tools.hearing.collectAsState()
    val voices by tools.voices.collectAsState()
    val enabled by tools.models.enabledModels.collectAsState()
    val aliases by tools.models.modelAliases.collectAsState()
    val custom by tools.models.customProviders.collectAsState()
    val usual by tools.models.selectedModel.collectAsState()
    var picking by remember { mutableStateOf(false) }
    CollapsingSettingsScaffold(title = stringResource(R.string.translator_options), onBack = onBack) {
        SettingsGroupColumn {
            val ears = hearing.configs.filter { it.type != SpeechEngineType.SYSTEM }
            val ear = hearing.earFor(options)
            SettingsGroup(title = stringResource(R.string.translator_ear), items = buildList {
                ears.forEach { config -> add {
                    val where = stringResource(if (config.type == SpeechEngineType.LOCAL) R.string.translator_here else R.string.translator_online)
                    Pick(config.name, if (tools.ready(config)) where else stringResource(R.string.translator_not_ready), config.id == ear?.id) { tools.change { it.copy(ear = config.id) } }
                } }
                add { Entry(Icons.Rounded.Add, R.string.translator_more_ears, stringResource(R.string.translator_more_ears_desc), tools.moreEars) }
            })
            SettingsGroup(title = stringResource(R.string.translator_brain), items = listOf {
                Entry(Icons.Rounded.Psychology, R.string.translator_model, options.model?.let { modelAliasDisplayName(it, aliases, custom) } ?: stringResource(R.string.translator_model_usual, modelAliasDisplayName(usual, aliases, custom))) { picking = true }
            })
            Hint(stringResource(R.string.translator_model_hint))
            SettingsGroup(title = stringResource(R.string.translator_voice), items = buildList {
                val chosen = voices.configs.find { it.id == options.voice } ?: voices.active?.takeIf { options.voice != PHONE }
                voices.configs.forEach { config -> add {
                    Pick(config.name, stringResource(if (config.type == SpeechEngineType.CLOUD) R.string.translator_online else R.string.translator_here), config.id == chosen?.id) { tools.change { it.copy(voice = config.id) } }
                } }
                if (voices.configs.none { it.type == SpeechEngineType.SYSTEM }) add {
                    Pick(stringResource(R.string.translator_phone_voice), stringResource(R.string.translator_here), chosen == null) { tools.change { it.copy(voice = PHONE) } }
                }
            })
            Hint(stringResource(R.string.translator_voice_hint))
            SettingsGroup(title = stringResource(R.string.translator_sound), items = listOf(
                {
                    val devices = listOf(SpeechInputDevices.AUTO to R.string.speech_input_device_auto, SpeechInputDevices.BUILTIN to R.string.speech_input_device_builtin, SpeechInputDevices.HEADSET to R.string.speech_input_device_headset)
                        .map { it.first to stringResource(it.second) }
                    SpeechDropdownItem(
                        title = stringResource(R.string.speech_input_device), description = stringResource(R.string.speech_input_device_desc), icon = Icons.Rounded.HeadsetMic,
                        selectedLabel = devices.first { it.first == SpeechInputDevices.normalize(hearing.inputDevice) }.second, options = devices, selectedKey = hearing.inputDevice, onSelect = tools.microphone,
                    )
                },
                { SpeakerItem(voices.outputDevice, tools.speaker) },
                {
                    val pauses = listOf(500, 800, 1200, 2000).map { it.toString() to stringResource(R.string.translator_seconds, "%.1f".format(it / 1000f)) }
                    SpeechDropdownItem(
                        title = stringResource(R.string.translator_pause), description = stringResource(R.string.translator_pause_desc), icon = Icons.Rounded.Timer,
                        selectedLabel = pauses.find { it.first == options.pauseMs.toString() }?.second.orEmpty(), options = pauses, selectedKey = options.pauseMs.toString(),
                        onSelect = { ms -> tools.change { it.copy(pauseMs = ms.toInt()) } },
                    )
                },
                { SwitchItem(R.string.translator_over, R.string.translator_over_desc, options.listenOver) { on -> tools.change { it.copy(listenOver = on) } } },
            ))
            Hint(stringResource(R.string.translator_private))
        }
    }
    if (picking) ModelPickerDialog(enabled.toList(), aliases, custom, options.model, { model -> tools.change { it.copy(model = model) }; picking = false }, { picking = false })
}

/** Not the id of a saved voice, so the one of the phone is used. */
internal const val PHONE = "phone"

@Composable
private fun Pick(name: String, about: String, chosen: Boolean, onChoose: () -> Unit) = SettingsItem(
    headlineContent = { Text(name) }, supportingContent = { Text(about) }, trailingContent = { RadioButton(chosen, onChoose) }, modifier = Modifier.clickable(onClick = onChoose),
)
