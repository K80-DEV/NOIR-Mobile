package com.newoether.agora.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SurroundSound
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.newoether.agora.R
import com.newoether.agora.data.SpeechOutputDevices

/** The speaker, chosen apart from the microphone. */
@Composable
internal fun SpeakerItem(device: String, onChoose: (String) -> Unit) {
    val devices = listOf(
        SpeechOutputDevices.AUTO to stringResource(R.string.speech_input_device_auto),
        SpeechOutputDevices.SPEAKER to stringResource(R.string.speaker_phone),
        SpeechOutputDevices.HEADSET to stringResource(R.string.speaker_headset),
    )
    SpeechDropdownItem(
        title = stringResource(R.string.speaker_title), description = stringResource(R.string.speaker_desc), icon = Icons.Rounded.SurroundSound,
        selectedLabel = (devices.find { it.first == device } ?: devices.first()).second, options = devices, selectedKey = device, onSelect = onChoose,
    )
}
