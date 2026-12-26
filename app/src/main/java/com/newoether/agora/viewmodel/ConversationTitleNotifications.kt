package com.newoether.agora.viewmodel

import android.content.Context
import com.newoether.agora.R
import com.newoether.agora.data.repository.SettingsRepository

/** Emits the foreground title outcome in the caller's existing ordered notification coroutine. */
internal suspend fun ConversationTitleGenerator.generateWithNotifications(
    conversationId: String,
    settings: SettingsRepository,
    appContext: Context,
    runtimeSnapshot: ConversationGenerationSnapshot? = null,
    includeReply: Boolean = false,
    chat: ConversationGenerationState? = null,
    onSnackbarSuspend: suspend (String) -> Unit,
) {
    val waited = chat != null && !includeReply && awaitAnswer(server(conversationId), chat)
    val snapshot = if (waited) chat?.generationSnapshot?.value else runtimeSnapshot
    when (generateAndPersist(conversationId, snapshot, includeReply = includeReply || waited) {
        if (settings.titleGenerationNotificationsEnabled.value) {
            onSnackbarSuspend(appContext.getString(R.string.snackbar_generating_title))
        }
    }) {
        is ConversationTitleGenerator.Result.Success -> {
            if (settings.titleGenerationNotificationsEnabled.value) {
                onSnackbarSuspend(appContext.getString(R.string.snackbar_title_generated))
            }
        }
        is ConversationTitleGenerator.Result.Failure -> {
            if (settings.titleGenerationNotificationsEnabled.value) {
                onSnackbarSuspend(appContext.getString(R.string.snackbar_title_error))
            }
        }
    }
}
