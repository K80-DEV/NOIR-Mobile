package com.newoether.agora.meeting

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.newoether.agora.ActivityLanguage
import com.newoether.agora.AgoraApplication
import com.newoether.agora.R
import com.newoether.agora.ShareRequest
import com.newoether.agora.SharedAttachmentSource
import com.newoether.agora.data.ModelUse
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.api.local.modelChip
import com.newoether.agora.data.pixelGeneration
import com.newoether.agora.di.AppContainer
import com.newoether.agora.shareLaunchIntent
import com.newoether.agora.ui.meeting.MeetingScreens
import com.newoether.agora.ui.meeting.MeetingTools
import com.newoether.agora.ui.theme.MainActivityTheme
import com.newoether.agora.util.AttachmentFiles
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal fun meetingsOf(container: AppContainer, context: Context, scope: CoroutineScope): Meetings =
    container.chatRuntime.speechInput.let { Meetings(context, scope, it.settings, it.localModels, it.localEngine) }

/** Records meetings, writes them down, and shows who said what. */
class MeetingActivity : ComponentActivity() {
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
            val speech = container.chatRuntime.speechInput
            val tools = MeetingTools(
                settings = speech.settings,
                savedKey = { provider -> container.settingsRepository.apiKeys.value.firstOrNull { it.provider.equals(provider, ignoreCase = true) }?.key?.takeIf(String::isNotBlank) },
                saveRecognizer = speech::upsert,
                microphone = speech::setInputDevice,
                tensor = { modelChip(applicationContext, ModelUse.LISTEN)?.let(::pixelGeneration) },
                ask = ::ask,
                share = ::share,
            )
            setContent {
                MainActivityTheme(settings, window) { _, _, _ ->
                    Surface(color = MaterialTheme.colorScheme.background) { MeetingScreens(container.meetings, tools, ::finish) }
                }
            }
        }
    }

    private fun fresh(name: String): File {
        val folder = File(File(cacheDir, "shared"), UUID.randomUUID().toString()).apply { mkdirs() }
        return File(folder, AttachmentFiles.sanitizeFileName(name))
    }

    /** Opens a new chat with the transcript attached. Nothing is sent before the user does it. */
    private fun ask(title: String, transcript: String) {
        val file = fresh("$title.md").apply { writeText(transcript) }
        val request = ShareRequest(UUID.randomUUID().toString(), getString(R.string.meeting_ask_text), listOf(SharedAttachmentSource(file.path, "$title.md", "text/markdown", file.length())))
        startActivity(shareLaunchIntent(this, request))
        finish()
    }

    private fun share(name: String, type: String, content: MeetingShare) {
        val file = when (content) {
            is MeetingShare.Text -> fresh(name).apply { writeText(content.text) }
            // Under its own name, and still the original even if the meeting is deleted while another app reads it.
            is MeetingShare.Sound -> fresh(name).also { content.file.copyTo(it, overwrite = true) }
        }
        val uri: Uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = android.content.ClipData.newRawUri(name, uri)
        startActivity(Intent.createChooser(send, null))
    }
}

internal sealed interface MeetingShare {
    class Text(val text: String) : MeetingShare
    class Sound(val file: File) : MeetingShare
}
