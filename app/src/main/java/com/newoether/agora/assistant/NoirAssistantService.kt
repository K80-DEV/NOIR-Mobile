package com.newoether.agora.assistant

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import com.newoether.agora.util.DebugLog

/** Makes NOIR a choice for the phone's digital assistant. Android keeps it bound while chosen. */
class NoirAssistantService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        running = this
    }

    override fun onShutdown() {
        if (running === this) running = null
        super.onShutdown()
    }

    override fun onDestroy() {
        if (running === this) running = null
        super.onDestroy()
    }

    override fun onLaunchVoiceAssistFromKeyguard() {
        open()
    }

    internal companion object {
        /** Asks Android for the page's address and a picture of the screen along with the panel. */
        private const val WITH_SCREEN = VoiceInteractionSession.SHOW_WITH_ASSIST or
            VoiceInteractionSession.SHOW_WITH_SCREENSHOT

        @Volatile
        private var running: NoirAssistantService? = null

        fun isChosen(context: Context): Boolean = running != null || runCatching {
            isActiveService(context, ComponentName(context, NoirAssistantService::class.java))
        }.getOrDefault(false)

        /** Opens the panel. False if NOIR is not the phone's assistant. */
        fun open(arguments: Bundle = Bundle(), withScreen: Boolean = false): Boolean {
            val service = running ?: return false
            return runCatching { service.showSession(arguments, if (withScreen) WITH_SCREEN else 0) }
                .onFailure { DebugLog.w("NoirAssistant", "The panel did not open", it) }
                .isSuccess
        }
    }
}

class NoirAssistantSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = AssistantPanelSession(this)
}
