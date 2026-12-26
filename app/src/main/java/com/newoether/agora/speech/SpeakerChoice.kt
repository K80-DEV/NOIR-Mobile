package com.newoether.agora.speech

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.newoether.agora.data.SpeechOutputDevices

/** Where NOIR's voices are heard. The voice that Android makes by itself always follows the system. */
internal object SpeakerChoice {
    @Volatile var device: String = SpeechOutputDevices.AUTO

    private val worn = setOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID,
    )

    /** Null leaves it to the system, also if nothing of the wanted kind is connected. */
    fun wanted(outputs: List<Int>, device: String): Int? = when (device) {
        SpeechOutputDevices.SPEAKER -> outputs.indexOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        SpeechOutputDevices.HEADSET -> outputs.indexOfFirst { it in worn }
        else -> -1
    }.takeIf { it >= 0 }

    fun find(context: Context): AudioDeviceInfo? {
        if (device == SpeechOutputDevices.AUTO) return null
        val outputs = context.getSystemService(AudioManager::class.java)?.getDevices(AudioManager.GET_DEVICES_OUTPUTS) ?: return null
        return wanted(outputs.map { it.type }, device)?.let { outputs[it] }
    }
}
