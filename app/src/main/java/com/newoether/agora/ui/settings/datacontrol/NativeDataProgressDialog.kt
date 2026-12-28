package com.newoether.agora.ui.settings.datacontrol

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.newoether.agora.R
import com.newoether.agora.speech.formatSize
import com.newoether.agora.ui.motion.MotionAwareCircularProgressIndicator
import com.newoether.agora.viewmodel.LocalModelProgress

/**
 * Blocking progress dialog for native backup work. A null [progress] shows an indeterminate
 * spinner (for example while an archive preview loads); otherwise a determinate bar and percent.
 */
@Composable
internal fun NativeDataProgressDialog(
    title: String,
    progress: Float? = null,
    models: LocalModelProgress? = null,
    note: String? = null,
    onCancel: (() -> Unit)? = null,
    onHide: (() -> Unit)? = null,
    onSkipModels: () -> Unit = {},
) {
    val view = LocalView.current
    // Downloads can take a while, and stop when the phone goes to sleep.
    DisposableEffect(view, models != null) {
        view.keepScreenOn = models != null
        onDispose { view.keepScreenOn = false }
    }
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = { onHide?.invoke() },
        properties = DialogProperties(
            dismissOnBackPress = onHide != null,
            dismissOnClickOutside = false,
        ),
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            if (progress == null) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(64.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    MotionAwareCircularProgressIndicator()
                }
            } else {
                val animated by animateFloatAsState(
                    targetValue = progress.coerceIn(0f, 1f),
                    label = "nativeDataProgress",
                )
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (models != null) Text(
                        stringResource(R.string.import_models_progress, models.name, models.number, models.count),
                        Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { animated },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        if (models != null) "${formatSize(models.bytes)} / ${formatSize(models.total)}"
                            else "${(progress.coerceIn(0f, 1f) * 100).toInt()}%",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (note != null) Text(
                        note,
                        Modifier.fillMaxWidth().padding(top = 16.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        dismissButton = if (onCancel == null) null else ({
            TextButton(onCancel) { Text(stringResource(R.string.cancel)) }
        }),
        confirmButton = {
            if (models != null) TextButton(onSkipModels) { Text(stringResource(R.string.import_models_skip)) }
            else if (onHide != null) TextButton(onHide) { Text(stringResource(R.string.export_hide)) }
        },
    )
}
