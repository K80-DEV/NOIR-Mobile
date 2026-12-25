package com.newoether.agora.group

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.lifecycle.lifecycleScope
import com.newoether.agora.ActivityLanguage
import com.newoether.agora.AgoraApplication
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.ui.group.GroupModels
import com.newoether.agora.ui.group.GroupScreens
import com.newoether.agora.ui.theme.MainActivityTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Group chats. An invite link or a notification opens it as well. */
class GroupActivity : ComponentActivity() {
    private val language = ActivityLanguage()

    /** What was opened from outside: an invite link, or the id of a seat. */
    private val opened = MutableStateFlow<String?>(null)

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(language.attach(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) receive(intent)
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
                        GroupScreens(container.groups, GroupModels(container), opened, ::keepScreenOn, ::finish)
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        runCatching { (application as AgoraApplication).requireContainer().groups.presence.closed(false) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receive(intent)
    }

    /** Other apps can send this. It only fills a form or opens a chat, and never joins or sends anything. */
    private fun receive(intent: Intent?) {
        val link = intent?.data ?: return
        opened.value = when {
            link.scheme == "noir" && link.host == "group" -> link.toString().take(8_000)
            link.scheme == "noir-group" -> link.lastPathSegment
            else -> null
        }
    }

    private fun keepScreenOn(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}
