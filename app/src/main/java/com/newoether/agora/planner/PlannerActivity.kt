package com.newoether.agora.planner

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import com.newoether.agora.ActivityLanguage
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.ui.planner.PlannerPage
import com.newoether.agora.ui.theme.MainActivityTheme

/** The user's calendar, to-do list and reminders. */
class PlannerActivity : ComponentActivity() {
    private val language = ActivityLanguage()

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(language.attach(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val settings = SettingsManager(applicationContext)
        setContent {
            MainActivityTheme(settings, window) { _, _, _ -> Surface(color = MaterialTheme.colorScheme.background) { PlannerPage(::finish) } }
        }
    }
}
