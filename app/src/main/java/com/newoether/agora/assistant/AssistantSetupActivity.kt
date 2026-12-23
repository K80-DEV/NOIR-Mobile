package com.newoether.agora.assistant

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.lifecycle.lifecycleScope
import com.newoether.agora.ActivityLanguage
import com.newoether.agora.AgoraApplication
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.ui.settings.SettingsAssistantPage
import com.newoether.agora.ui.theme.MainActivityTheme
import kotlinx.coroutines.launch

/** The assistant's settings page on its own, for the panel and for Android's assistant settings. */
class AssistantSetupActivity : ComponentActivity() {
    private val language = ActivityLanguage()

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(language.attach(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        lifecycleScope.launch {
            val container = (application as AgoraApplication).awaitContainer()
            if (container == null) {
                finish()
                return@launch
            }
            val settings = SettingsManager(applicationContext)
            setContent {
                MainActivityTheme(settings, window) { _, _, _ ->
                    Surface(color = MaterialTheme.colorScheme.background) {
                        SettingsAssistantPage(
                            container.assistantPreferences, container.settingsRepository, onBack = ::finish,
                        )
                    }
                }
            }
        }
    }
}
