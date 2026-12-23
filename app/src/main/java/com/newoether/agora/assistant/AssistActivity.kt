package com.newoether.agora.assistant

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.newoether.agora.MainActivity

/** Answers the assistant button of phones, headsets and launchers that start an app for it. */
class AssistActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!NoirAssistantService.open(withScreen = true)) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        finish()
    }
}
