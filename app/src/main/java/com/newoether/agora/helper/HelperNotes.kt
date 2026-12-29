package com.newoether.agora.helper

import android.app.Notification
import android.content.Context
import android.provider.Telephony
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import com.newoether.agora.assistant.DeviceReplies

/** A notification as a message, or as a sign that the user has answered. */
internal object HelperNotes {
    class Seen(val app: String, val chat: String, val messages: List<Incoming>, /** The last word in this chat is the user's own. */ val answered: Boolean)

    fun read(context: Context, shown: StatusBarNotification): Seen? {
        val note = shown.notification
        if (shown.packageName == context.packageName || note.flags and (Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_ONGOING_EVENT) != 0) return null
        if (note.category in setOf(Notification.CATEGORY_TRANSPORT, Notification.CATEGORY_PROGRESS, Notification.CATEGORY_SERVICE, Notification.CATEGORY_CALL, Notification.CATEGORY_ALARM)) return null
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(note)
        val title = clean(style?.conversationTitle ?: note.extras.getCharSequence(Notification.EXTRA_TITLE)).take(MOST_TITLE)
        if (title.isEmpty()) return null
        val app = shown.packageName
        val name = DeviceReplies.label(context, app)
        val kind = when {
            app in DeviceReplies.MAILS -> SourceKind.MAIL
            style != null || app == Telephony.Sms.getDefaultSmsPackage(context) || note.category == Notification.CATEGORY_MESSAGE -> SourceKind.MESSAGES
            else -> SourceKind.OTHER
        }
        val answerable = DeviceReplies.replyAction(note) != null
        fun of(sender: String, text: String, at: Long, stamp: String, subject: String = "") = Incoming(
            kind, app, name, title, sender.ifEmpty { title }, text.take(MOST_TEXT), at, shown.key, subject, group = style?.isGroupConversation == true, answerable = answerable, stamp = stamp,
        )
        if (style != null) {
            val latest = style.messages.takeLast(MOST_MESSAGES)
            val own = latest.indexOfLast { it.person == null || it.person?.name.toString() == style.user.name.toString() }
            return Seen(app, title, latest.drop(own + 1).mapNotNull { message ->
                val text = message.text?.toString()?.trim().orEmpty()
                if (text.isEmpty()) null else of(clean(message.person?.name).take(MOST_TITLE), text, message.timestamp, "${message.timestamp}")
            }, own >= 0 && own == latest.lastIndex)
        }
        val text = note.extras.run { getCharSequence(Notification.EXTRA_BIG_TEXT) ?: getCharSequence(Notification.EXTRA_TEXT) }?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return null
        // An app may show the same text again and again. It is one message on one day.
        val at = note.`when`.takeIf { it > 0 } ?: shown.postTime
        return Seen(app, title, listOf(of(title, text, at, "${at / 86_400_000}", if (kind == SourceKind.MAIL) text.lineSequence().first().take(120) else "")), false)
    }

    private fun clean(text: CharSequence?) = text?.toString()?.replace(Regex("\\s+"), " ")?.trim().orEmpty()

    private const val MOST_TITLE = 80
    private const val MOST_TEXT = 4000
    private const val MOST_MESSAGES = 10
}
