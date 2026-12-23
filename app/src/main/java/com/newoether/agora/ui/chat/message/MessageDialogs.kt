package com.newoether.agora.ui.chat.message

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import com.newoether.agora.ui.motion.MotionAwareCircularProgressIndicator as CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.res.stringResource
import com.newoether.agora.R
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.Participant
import com.newoether.agora.data.CustomProviderConfig
import com.newoether.agora.data.modelDisplayName
import com.newoether.agora.ui.components.InfoDialog
import com.newoether.agora.ui.theme.WithUiFontSize
import com.newoether.agora.model.PromptCacheLoss
import com.newoether.agora.viewmodel.PromptCacheWatch
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Read-only message metadata (timestamp + resolved model name) shown from the overflow menu. */
@Composable
internal fun MessageInfoDialog(
    message: ChatMessage,
    modelAliases: Map<String, String>,
    showProviderName: Boolean,
    customProviders: List<CustomProviderConfig> = emptyList(),
    /** All messages of the chat, for the share of the whole chat. */
    chat: () -> List<ChatMessage> = { emptyList() },
    onDismiss: () -> Unit
) {
    val sdf = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }
    val dateString = if (message.timestamp == 0L) stringResource(R.string.unknown)
        else sdf.format(Date(message.timestamp))
    val modelName = message.modelName
    val modelDisplay = if (modelName != null) {
        modelDisplayName(modelName, modelAliases, customProviders, showProviderName)
    } else stringResource(R.string.unknown)
    val tokenUsage = tokenUsagePresentation(message.tokenUsage)
    val inputTokens = when {
        tokenUsage.input == null -> "—"
        else -> stringResource(R.string.token_count, tokenUsage.input)
    }
    val generationSpeed = tokenUsage.generationTokensPerSecond?.let {
        String.format(Locale.getDefault(), "~%.1f token/s", it)
    } ?: "—"
    val outputTokens = tokenUsage.output?.let {
        stringResource(R.string.token_count, it)
    } ?: "—"

    InfoDialog(
        title = stringResource(R.string.message_info),
        lines = buildList {
            add(stringResource(R.string.time_with_label, dateString))
            if (message.participant == Participant.MODEL) {
                add(stringResource(R.string.model_with_label, modelDisplay))
                add(stringResource(R.string.input_tokens_with_label, inputTokens))
                addAll(cacheLines(message, tokenUsage, chat))
                add(stringResource(R.string.output_tokens_with_label, outputTokens))
                add(stringResource(R.string.generation_speed_with_label, generationSpeed))
            }
        },
        onDismiss = onDismiss,
    )
}

/** How much the provider did not have to read again, and what most likely made it do so. */
@Composable
private fun cacheLines(message: ChatMessage, usage: TokenUsagePresentation, chat: () -> List<ChatMessage>): List<String> {
    if (usage.input == null) return emptyList()
    val percent = NumberFormat.getPercentInstance()
    val share = usage.cacheHitFraction
    val whole = remember(message.id) { chat().filter { it.participant == Participant.MODEL }.takeIf { it.size > 1 }?.let { all -> cacheShare(all.map { it.tokenUsage }) } }
    val loss = message.tokenUsage?.responseDetails?.cacheLoss?.takeIf { share != null && share < PromptCacheWatch.LOW_SHARE }
    return listOfNotNull(
        if (share == null) stringResource(R.string.cache_not_reported)
        else stringResource(R.string.cache_reply, percent.format(share), usage.cachedInput ?: 0),
        whole?.let { stringResource(R.string.cache_chat, percent.format(it)) },
        loss?.let { stringResource(R.string.cache_reason, stringResource(cacheLossText(it))) },
    )
}

@StringRes
private fun cacheLossText(loss: PromptCacheLoss): Int = when (loss) {
    PromptCacheLoss.FIRST -> R.string.cache_loss_first
    PromptCacheLoss.MODEL -> R.string.cache_loss_model
    PromptCacheLoss.TOOLS -> R.string.cache_loss_tools
    PromptCacheLoss.TIME -> R.string.cache_loss_time
    PromptCacheLoss.PROMPT -> R.string.cache_loss_prompt
    PromptCacheLoss.HISTORY -> R.string.cache_loss_history
    PromptCacheLoss.SHORT -> R.string.cache_loss_short
    PromptCacheLoss.PAUSE -> R.string.cache_loss_pause
    PromptCacheLoss.PROVIDER -> R.string.cache_loss_provider
}

/** Specialized confirmation: Compact deletion reparents descendants and removes only the pill. */
@Composable
internal fun ContextCompactDeleteDialog(
    enabled: Boolean = true,
    pending: Boolean = false,
    scopeNote: String? = null,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = { if (!pending) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = !pending,
            dismissOnClickOutside = !pending,
        ),
        title = { WithUiFontSize {
            Text(
                stringResource(R.string.delete_compact_message_title),
                fontWeight = FontWeight.Bold,
            )
        } },
        text = { ScrollableDeleteDialogBody(R.string.delete_compact_message_confirm, scopeNote) },
        confirmButton = { WithUiFontSize {
            TextButton(
                onClick = onConfirm,
                enabled = enabled && !pending,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
            ) {
                if (pending) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 3.dp)
                } else {
                    Text(stringResource(R.string.delete))
                }
            }
        } },
        dismissButton = { WithUiFontSize {
            TextButton(onClick = onDismiss, enabled = enabled && !pending) {
                Text(stringResource(R.string.cancel))
            }
        } },
    )
}

/** Destructive confirmation for deleting a single message (and its subtree). */
@Composable
internal fun MessageDeleteDialog(
    deletesConversation: Boolean = false,
    enabled: Boolean = true,
    pending: Boolean = false,
    scopeNote: String? = null,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = { if (!pending) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = !pending,
            dismissOnClickOutside = !pending,
        ),
        title = { WithUiFontSize {
            Text(
                stringResource(
                    if (deletesConversation) R.string.delete_conversation_title
                    else R.string.delete_message_title,
                ),
                fontWeight = FontWeight.Bold,
            )
        } },
        text = {
            ScrollableDeleteDialogBody(
                if (deletesConversation) R.string.delete_conversation_from_message_confirm
                else R.string.delete_message_confirm,
                scopeNote,
            )
        },
        confirmButton = { WithUiFontSize {
            TextButton(
                onClick = onConfirm,
                enabled = enabled && !pending,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
            ) {
                if (pending) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 3.dp)
                } else {
                    Text(stringResource(R.string.delete))
                }
            }
        } },
        dismissButton = { WithUiFontSize {
            TextButton(onClick = onDismiss, enabled = enabled && !pending) {
                Text(stringResource(R.string.cancel))
            }
        } }
    )
}

@Composable
private fun ScrollableDeleteDialogBody(@StringRes warning: Int, scopeNote: String?) {
    WithUiFontSize {
        Box(Modifier.verticalScroll(rememberScrollState())) {
            Text(stringResource(warning) + scopeNote.suffix())
        }
    }
}

private fun String?.suffix(): String = this?.let { "\n\n$it" }.orEmpty()
