package com.newoether.agora.assistant

import com.newoether.agora.profile.Outgoing
import com.newoether.agora.profile.Signer
import android.app.KeyguardManager
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Telephony
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import com.newoether.agora.R
import com.newoether.agora.viewmodel.GenerationContext
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

/**
 * Reads new messages from their notifications and answers with the Reply button in them, as a watch
 * does. Only for apps the user chose, only while the notification is there, and nothing is kept.
 */
internal class DeviceReplies(
    private val context: Context,
    private val contacts: DeviceContacts,
    private val question: DeviceQuestion,
    private val apps: () -> Set<String>,
    private val locked: () -> Boolean = { context.getSystemService(KeyguardManager::class.java).isKeyguardLocked },
    private val allowed: () -> Boolean = { NoirNotificationService.isAllowed(context) },
    private val open: () -> List<StatusBarNotification>? = { NoirNotificationService.open(context) },
    private val signer: Signer? = null,
) {
    private class Chat(val key: String, val app: String, val title: String, val group: Boolean, val notification: Notification) {
        val reply = replyAction(notification)
        val name get() = "$title in $app"
    }

    val ready get() = apps().isNotEmpty() && allowed()

    private suspend fun chats(): List<Chat>? {
        // Android connects the service within a moment after it was started again.
        var all = open()
        repeat(CONNECT_TRIES) {
            if (all == null) {
                delay(WAIT_MS)
                all = open()
            }
        }
        val chosen = apps()
        return all?.filter { it.packageName in chosen && it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 }?.mapNotNull { open ->
            val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(open.notification)
            val title = (style?.conversationTitle ?: open.notification.extras.getCharSequence(Notification.EXTRA_TITLE))
                ?.toString()?.replace(Regex("\\s+"), " ")?.trim()?.take(MOST_TITLE)
            if (title.isNullOrEmpty()) return@mapNotNull null
            Chat(open.key, label(context, open.packageName), title, style?.isGroupConversation == true, open.notification)
                .takeIf { it.reply != null }
        }
    }

    suspend fun read(input: JSONObject): String {
        if (locked()) return DeviceMessages.LOCKED
        val found = (chats() ?: return NOT_CONNECTED).filter { fits(it, input.optString("from"), input.optString("app")) }
        if (found.isEmpty()) return "No open message notifications. Messages that were already read or swiped away are not here."
        return JSONArray(found.take(MOST_CHATS).map { chat ->
            JSONObject().put("app", chat.app).put("chat", chat.title).put("group", chat.group).put("messages", JSONArray(messages(chat.notification)))
        }).toString()
    }

    suspend fun reply(input: JSONObject, ctx: GenerationContext): String {
        val typed = input.getString("text")
        if (typed.isBlank()) return "Error: the message is empty."
        val to = input.getString("to")
        if (to.isBlank()) return "Error: say whom to answer."
        if (locked()) return DeviceMessages.LOCKED
        val all = chats() ?: return NOT_CONNECTED
        val near = all.filter { fits(it, to, input.optString("app")) }
        val chat = near.filter { DeviceActions.plain(it.title) == DeviceActions.plain(to) }.ifEmpty { near }.let { found ->
            found.singleOrNull() ?: return if (found.isEmpty()) {
                "Error: no open message notification from \"$to\"." +
                    (if (all.isEmpty()) "" else " There are: ${all.joinToString { it.name }}.") + " device_message starts a message without one."
            } else "Error: not clear which one is meant. Ask the user. Found: ${found.joinToString { it.name }}"
        }
        val text = signer?.sign(typed, Outgoing(chat.app, names = listOf(chat.title)), input.optString("signoff").ifBlank { null }) ?: typed
        // Whoever writes chooses the name shown here, so only one from the contacts counts as named by the user.
        val names = if (contacts.isContact(chat.title)) listOf(chat.title) else emptyList()
        question.refusal(ctx, names, "", R.string.assistant_ask_send, arrayOf("${chat.title} (${chat.app})", text), R.string.assistant_send)
            ?.let { return it }
        // The answer may have taken minutes.
        if (locked()) return DeviceMessages.LOCKED
        val current = chats()?.firstOrNull { it.key == chat.key && it.title == chat.title && it.app == chat.app }
            ?: return "Error: the notification is gone. Nothing was sent. device_message still works."
        return send(current, text)
    }

    /** Answers one open notification. Null once it was sent, else what went wrong. */
    suspend fun answer(key: String, text: String): String? {
        if (locked()) return DeviceMessages.LOCKED
        val chat = (chats() ?: return NOT_CONNECTED).firstOrNull { it.key == key } ?: return GONE
        return send(chat, text).takeUnless { it.startsWith("Sent") }
    }

    private suspend fun send(chat: Chat, text: String): String {
        val action = chat.reply!!
        val target = action.actionIntent ?: return CANNOT
        // The text would be lost without a word in one that cannot be filled in.
        if (Build.VERSION.SDK_INT >= 31 && target.isImmutable) return CANNOT
        val inputs = action.remoteInputs!!
        val filled = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        RemoteInput.addResultsToIntent(inputs, filled, Bundle().apply {
            putCharSequence(inputs.first { it.allowFreeFormInput }.resultKey, text)
        })
        RemoteInput.setResultsSource(filled, RemoteInput.SOURCE_FREE_FORM_INPUT)
        // Only the last messages are shown, so their number says nothing once there are many.
        fun mine(notification: Notification) = messages(notification).count { it.optString("text") == text.take(MOST_TEXT) }
        val before = mine(chat.notification)
        try {
            target.send(context, 0, filled)
        } catch (_: PendingIntent.CanceledException) {
            return "Error: the notification is no longer valid. Nothing was sent. device_message still works."
        }
        // The app takes the notification away or adds the reply to it.
        repeat(CONFIRM_TRIES) {
            delay(WAIT_MS)
            val now = open()?.firstOrNull { it.key == chat.key }?.notification ?: return "Sent to ${chat.name}."
            val history = now.extras.getCharSequenceArray(Notification.EXTRA_REMOTE_INPUT_HISTORY).orEmpty()
            if (history.any { it.toString() == text } || mine(now) > before) {
                return "Sent to ${chat.name}."
            }
        }
        return "${chat.app} has the reply to ${chat.title}, but has not confirmed that it went out. Do not send it again without asking."
    }

    private fun fits(chat: Chat, person: String, app: String): Boolean {
        fun words(text: String) = text.split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).map(DeviceActions::plain).filter { it.isNotEmpty() }
        val title = words(chat.title)
        return words(person).all { it in title } && (person.isBlank() || words(person).isNotEmpty() || person.trim() == chat.title) &&
            (app.isBlank() || DeviceActions.plain(app) in DeviceActions.plain(chat.app))
    }

    internal companion object {
        const val GONE = "Error: the notification is gone. Nothing was sent."
        private const val MOST_CHATS = 20
        private const val MOST_MESSAGES = 10
        private const val MOST_TEXT = 1_000
        private const val MOST_TITLE = 60
        private const val WAIT_MS = 300L
        private const val CONNECT_TRIES = 5
        private const val CONFIRM_TRIES = 10
        private const val NOT_CONNECTED = "Error: Android has not given access to the notifications yet. The user can check it in the assistant's setup."
        private const val CANNOT = "Error: this app does not take replies from the notification. device_message still works."

        /** Messengers to offer in the settings, if they are installed. */
        private val KNOWN = listOf(
            "com.whatsapp", "com.whatsapp.w4b", "org.thoughtcrime.securesms", "org.telegram.messenger", "org.telegram.messenger.web",
            "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.facebook.orca", "com.instagram.android",
            "com.discord", "im.vector.app", "io.element.android.x", "ch.threema.app", "network.loki.messenger", "com.viber.voip",
            "jp.naver.line.android", "com.tencent.mm", "com.Slack", "com.microsoft.teams", "com.google.android.apps.dynamite",
            "com.beeper.android",
        )

        /** Mail apps, for those who have not connected their mailbox. A notification only shows the beginning of a mail. */
        val MAILS = setOf(
            "com.google.android.gm", "com.microsoft.office.outlook", "ch.protonmail.android", "eu.faircode.email", "com.fsck.k9", "net.thunderbird.android", "com.samsung.android.email.provider",
            "com.yahoo.mobile.client.android.mail", "com.fastmail.app", "me.bluemail.mail", "com.readdle.spark", "de.gmx.mobile.android.mail", "de.web.mobile.android.mail", "com.tutao.tutanota",
        )

        fun label(context: Context, name: String): String = runCatching {
            context.packageManager.run { getApplicationLabel(getApplicationInfo(name, 0)).toString() }
        }.getOrDefault(name)

        /** Installed messengers, and other apps that show a notification with a Reply button right now, by name. */
        fun candidates(context: Context, chosen: Set<String>, everything: Boolean = false): List<Pair<String, String>> {
            val showing = NoirNotificationService.open(context).orEmpty().filter { everything && it.isClearable || replyAction(it.notification) != null }.map { it.packageName }
            return (KNOWN + (if (everything) MAILS else emptyList()) + listOfNotNull(Telephony.Sms.getDefaultSmsPackage(context)) + showing + chosen).distinct()
                .filter { name -> name != context.packageName && runCatching { context.packageManager.getApplicationInfo(name, 0).enabled }.getOrDefault(false) }
                .map { it to label(context, it) }.sortedBy { it.second.lowercase() }
        }

        fun replyAction(notification: Notification): NotificationCompat.Action? {
            val shown = (0 until NotificationCompat.getActionCount(notification)).mapNotNull { NotificationCompat.getAction(notification, it) }
            val usable = (shown + NotificationCompat.getInvisibleActions(notification) + NotificationCompat.WearableExtender(notification).actions)
                .filter { action -> action.remoteInputs.orEmpty().any { it.allowFreeFormInput } }
            return usable.firstOrNull { it.semanticAction == NotificationCompat.Action.SEMANTIC_ACTION_REPLY } ?: usable.firstOrNull()
        }

        private fun messages(notification: Notification): List<JSONObject> {
            val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
            if (style == null) {
                val text = notification.extras.run { getCharSequence(Notification.EXTRA_BIG_TEXT) ?: getCharSequence(Notification.EXTRA_TEXT) }
                return listOf(JSONObject().put("text", text?.toString().orEmpty().take(MOST_TEXT)).put("time", time(notification.`when`)))
            }
            return style.messages.takeLast(MOST_MESSAGES).map {
                JSONObject().put("from", it.person?.name?.toString()?.take(MOST_TITLE) ?: "the user")
                    .put("text", it.text?.toString().orEmpty().take(MOST_TEXT)).put("time", time(it.timestamp))
            }
        }

        private fun time(at: Long) =
            Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDateTime().truncatedTo(ChronoUnit.MINUTES).toString()
    }
}
