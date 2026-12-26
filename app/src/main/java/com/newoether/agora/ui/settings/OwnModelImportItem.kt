package com.newoether.agora.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.newoether.agora.R
import com.newoether.agora.data.ModelUse
import com.newoether.agora.speech.OwnModelException
import com.newoether.agora.speech.formatSize
import kotlinx.coroutines.launch

/** Where the makers of sherpa-onnx keep voices and models for transcription. */
private const val VOICES = "https://github.com/k2-fsa/sherpa-onnx/releases/tag/tts-models"
private const val EARS = "https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models"

/** Adds a voice or a model for transcription from the user's own files. */
@Composable
internal fun OwnModelImportItem(use: ModelUse, bring: suspend (List<Uri>, (Long) -> Unit, () -> Unit) -> Unit) {
    val scope = rememberCoroutineScope()
    val links = LocalUriHandler.current
    var read by remember { mutableStateOf<Long?>(null) }
    var trying by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<OwnModelException?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { picked ->
        if (picked.isEmpty() || read != null) return@rememberLauncherForActivityResult
        read = 0
        scope.launch {
            try {
                bring(picked, { read = it }) { trying = true }
            } catch (e: OwnModelException) {
                problem = e
            } finally {
                read = null
                trying = false
            }
        }
    }
    val busy = read
    SettingsItem(
        headlineContent = { Text(stringResource(R.string.own_model_import)) },
        supportingContent = {
            Column {
                Text(
                    when {
                        trying -> stringResource(R.string.own_model_trying)
                        busy != null -> stringResource(R.string.own_model_reading, formatSize(busy))
                        use == ModelUse.SPEAK -> stringResource(R.string.own_model_import_voice)
                        else -> stringResource(R.string.own_model_import_ear)
                    },
                )
                Row {
                    TextButton(enabled = busy == null, onClick = { picker.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.own_model_pick)) }
                    TextButton(onClick = { runCatching { links.openUri(if (use == ModelUse.SPEAK) VOICES else EARS) } }) { Text(stringResource(R.string.own_model_find)) }
                }
            }
        },
        leadingContent = { Icon(Icons.Rounded.FileOpen, null, tint = MaterialTheme.colorScheme.primary) },
    )
    problem?.let { found ->
        AlertDialog(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            onDismissRequest = { problem = null },
            title = { Text(stringResource(R.string.own_model_failed), fontWeight = FontWeight.Bold) },
            text = { Text(ownModelProblem(found)) },
            confirmButton = { TextButton(onClick = { problem = null }) { Text(stringResource(R.string.notebook_close)) } },
        )
    }
}

@Composable
private fun ownModelProblem(problem: OwnModelException): String = when (problem.reason) {
    OwnModelException.Reason.UNKNOWN -> stringResource(R.string.own_model_unknown)
    OwnModelException.Reason.FORMAT -> stringResource(R.string.own_model_format)
    OwnModelException.Reason.STREAMING -> stringResource(R.string.own_model_streaming)
    OwnModelException.Reason.OTHER_USE -> stringResource(R.string.own_model_other_use)
    OwnModelException.Reason.NO_TOKENS -> stringResource(R.string.own_model_tokens)
    OwnModelException.Reason.NO_VOCODER -> stringResource(R.string.own_model_vocoder)
    OwnModelException.Reason.NO_PRONUNCIATION -> stringResource(R.string.own_model_espeak)
    OwnModelException.Reason.TOO_LARGE -> stringResource(R.string.own_model_large)
    OwnModelException.Reason.NO_SPACE -> stringResource(R.string.own_model_space)
    OwnModelException.Reason.UNSAFE -> stringResource(R.string.own_model_unsafe)
    OwnModelException.Reason.FAILED -> stringResource(R.string.own_model_no_run, problem.message.orEmpty())
}
