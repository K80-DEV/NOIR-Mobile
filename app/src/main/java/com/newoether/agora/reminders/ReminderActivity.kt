package com.newoether.agora.reminders

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import com.newoether.agora.ActivityLanguage
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.ui.settings.RemindersPage
import com.newoether.agora.ui.theme.MainActivityTheme

/** The list, from a notification. The phone has to be unlocked. */
class ReminderActivity : ComponentActivity() {
    private val language = ActivityLanguage()

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(language.attach(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val settings = SettingsManager(applicationContext)
        setContent {
            MainActivityTheme(settings, window) { _, _, _ -> Surface(color = MaterialTheme.colorScheme.background) { RemindersPage(::finish) } }
        }
    }
}
