package com.newoether.agora.assistant

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.RemoteException
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/**
 * Android makes the assistant's speech service the phone's default one, and other apps then ask it
 * for dictation. NOIR hands those requests to the recognizer that was already on the phone, so
 * voice typing elsewhere keeps working. NOIR neither hears nor stores what is said.
 */
class RelayRecognitionService : RecognitionService() {
    private var other: SpeechRecognizer? = null

    override fun onStartListening(intent: Intent, callback: Callback) {
        release()
        val target = installedRecognizer(this)
        if (target == null) {
            callback.relay { error(SpeechRecognizer.ERROR_CLIENT) }
            return
        }
        other = SpeechRecognizer.createSpeechRecognizer(this, target).apply {
            setRecognitionListener(Relay(callback))
            startListening(Intent(intent).setComponent(null))
        }
    }

    override fun onStopListening(callback: Callback) {
        other?.stopListening()
    }

    override fun onCancel(callback: Callback) = release()

    override fun onDestroy() {
        release()
        super.onDestroy()
    }

    private fun release() {
        val old = other ?: return
        other = null
        runCatching {
            old.cancel()
            old.destroy()
        }
    }

    private class Relay(private val to: Callback) : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = to.relay { readyForSpeech(params ?: Bundle()) }
        override fun onBeginningOfSpeech() = to.relay { beginningOfSpeech() }
        override fun onRmsChanged(rmsdB: Float) = to.relay { rmsChanged(rmsdB) }
        override fun onBufferReceived(buffer: ByteArray?) = to.relay { bufferReceived(buffer ?: ByteArray(0)) }
        override fun onEndOfSpeech() = to.relay { endOfSpeech() }
        override fun onError(error: Int) = to.relay { error(error) }
        override fun onResults(results: Bundle?) = to.relay { results(results ?: Bundle()) }
        override fun onPartialResults(partialResults: Bundle?) =
            to.relay { partialResults(partialResults ?: Bundle()) }
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    internal companion object {
        private const val GOOGLE = "com.google.android.googlequicksearchbox"

        /** The asking app may be gone by now; there is nobody left to tell. */
        private fun Callback.relay(send: Callback.() -> Unit) {
            try {
                send()
            } catch (_: RemoteException) {
            }
        }

        fun installedRecognizer(context: Context): ComponentName? {
            val others = context.packageManager
                .queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
                .mapNotNull { it.serviceInfo }
                .filter { it.packageName != context.packageName }
            return (others.firstOrNull { it.packageName == GOOGLE } ?: others.firstOrNull())
                ?.let { ComponentName(it.packageName, it.name) }
        }
    }
}
