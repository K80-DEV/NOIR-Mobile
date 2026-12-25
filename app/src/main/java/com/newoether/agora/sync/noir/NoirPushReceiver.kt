package com.newoether.agora.sync.noir

import com.newoether.agora.AgoraApplication
import com.newoether.agora.service.AppForegroundTracker
import com.newoether.agora.service.LongTaskNotifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage

@Serializable
internal data class NoirPushMessage(
    val type: String,
    val id: String = "",
    val tool: String = "",
    val user: String = "",
    /** Null if the command is too long for a message. The app then loads it from the server. */
    val preview: String? = null,
    /** When the request expires, in seconds since 1970 by the clock of the server. */
    val until: Long = 0,
    /** For a long task of the server: "done", or "paused" if it waits for the user. */
    val status: String = "",
    val chat: String = "",
    val title: String = "",
    val text: String = "",
) {
    fun approval(now: Long = System.currentTimeMillis() / 1000): NoirApproval? =
        // The provider drops old messages, so a request that looks expired only means that the clocks differ.
        if (type != "command" || id.isEmpty()) null
        else NoirApproval(id, tool, user, preview.orEmpty(), left = (until - now).coerceIn(MIN_LEFT, MAX_LEFT).toInt())

    companion object {
        private const val MIN_LEFT = 30L
        private const val MAX_LEFT = 300L
        private val json = Json { ignoreUnknownKeys = true }

        fun read(message: PushMessage): NoirPushMessage? =
            // Anything that is not encrypted for this phone does not come from the server.
            if (!message.decrypted) null
            else runCatching { json.decodeFromString<NoirPushMessage>(message.content.decodeToString()) }.getOrNull()
    }
}

/** Gets the messages of the push app. The UnifiedPush library has already decrypted them. */
class NoirPushReceiver : PushService() {
    private fun withPush(block: suspend (NoirPush, NoirConnection) -> Unit) {
        val app = application as AgoraApplication
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            app.awaitContainer()?.let { block(it.noirPush, it.noir) }
        }
    }

    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        val keys = endpoint.pubKeySet ?: return
        withPush { push, _ -> push.onEndpoint(NoirPushEndpoint(endpoint.url, keys.pubKey, keys.auth)) }
    }

    override fun onMessage(message: PushMessage, instance: String) {
        val received = NoirPushMessage.read(message) ?: return
        if (received.type == "test") return NoirApprovalNotifier.postTest(this)
        if (received.type == "long_task" && received.chat.isNotEmpty()) {
            return LongTaskNotifier.postFromServer(this, received.chat, received.status == "done", received.title, received.text)
        }
        val approval = received.approval() ?: return
        // An open app has its own connection and shows the request itself.
        if (AppForegroundTracker.foreground.value) return
        // At once, because Android may stop the process before the rest of the app has started.
        NoirApprovalNotifier.post(this, approval)
        withPush { _, noir -> noir.pushed(approval) }
    }

    override fun onRegistrationFailed(reason: FailedReason, instance: String) = lost(when (reason) {
        FailedReason.NETWORK -> NoirPushState.Reason.NETWORK
        FailedReason.ACTION_REQUIRED -> NoirPushState.Reason.PROVIDER_OPEN
        else -> NoirPushState.Reason.PROVIDER
    })

    override fun onUnregistered(instance: String) = lost(NoirPushState.Reason.PROVIDER)

    private fun lost(reason: NoirPushState.Reason) = withPush { push, _ ->
        if (push.onLost(reason)) NoirApprovalNotifier.postPushStopped(this)
    }
}
