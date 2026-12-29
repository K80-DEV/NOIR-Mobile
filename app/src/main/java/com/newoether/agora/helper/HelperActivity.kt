package com.newoether.agora.helper

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.newoether.agora.ActivityLanguage
import com.newoether.agora.NoirApplication
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.ui.settings.HelperCards
import com.newoether.agora.ui.theme.MainActivityTheme
import kotlinx.coroutines.launch

/** What was found in new messages, from a notification. The phone has to be unlocked, because nothing here is shown over the lock screen. */
class HelperActivity : ComponentActivity() {
    private val language = ActivityLanguage()
    private var asked by mutableStateOf<Pair<String?, String?>>(null to null)

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(language.attach(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) take(intent)
        lifecycleScope.launch {
            val container = (application as NoirApplication).awaitContainer()
            if (container == null) {
                finish()
                return@launch
            }
            val settings = SettingsManager(applicationContext)
            setContent {
                MainActivityTheme(settings, window) { _, _, _ ->
                    Surface(color = MaterialTheme.colorScheme.background) { HelperCards(container.helper, asked.first, asked.second, ::finish) }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    private fun take(intent: Intent) {
        asked = intent.getStringExtra(CARD) to intent.action.takeIf { it == WRITE || it == QUIET }
    }

    internal companion object {
        const val CARD = "card"
        const val WRITE = "com.newoether.agora.helper.WRITE"
        const val QUIET = "com.newoether.agora.helper.QUIET"
    }
}
