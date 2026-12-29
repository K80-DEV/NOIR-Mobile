package com.newoether.agora.helper

import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import com.newoether.agora.R
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** The day and time of an appointment as the user reads it. */
internal fun Appointment.shown(): String {
    val day = DateTimeFormatter.ofPattern("EEE").format(begin()) + ", " + DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(begin())
    val clock = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
    val end = finish()
    return when {
        wholeDay && end.toLocalDate() != begin().toLocalDate().plusDays(1) -> "$day \u2013 " + DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(end.minusDays(1))
        wholeDay -> day
        this.end.isEmpty() -> "$day, ${clock.format(begin())}"
        end.toLocalDate() == begin().toLocalDate() -> "$day, ${clock.format(begin())} \u2013 ${clock.format(end)}"
        else -> "$day, ${clock.format(begin())} \u2013 ${DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).format(end)}"
    }
}

/** Tells what was found. Sending is not among the buttons: that needs the page, where the whole text can be read. */
internal class HelperNotifier(private val context: Context, private val canWrite: () -> Boolean) {
    private val manager get() = context.getSystemService(NotificationManager::class.java)

    fun tell(card: Card) {
        val event = card.appointment?.takeIf { card.event == Step.WAITING || card.event == Step.DONE }
        val source = card.source
        val from = context.getString(R.string.helper_from, source.appName, source.sender)
        val title = when {
            event == null -> context.getString(R.string.helper_answer, source.sender)
            card.event == Step.DONE -> context.getString(when (card.change) {
                Change.NEW -> R.string.helper_added
                Change.CHANGE -> R.string.helper_changed
                Change.CANCEL -> R.string.helper_removed
            }, event.title)
            else -> context.getString(when (card.change) {
                Change.NEW -> R.string.helper_add_ask
                Change.CHANGE -> R.string.helper_change_ask
                Change.CANCEL -> R.string.helper_cancel_ask
            }, event.title)
        }
        val lines = listOfNotNull(
            event?.let { it.shown() + if (it.place.isEmpty()) "" else "\n${it.place}" },
            card.why.takeIf { card.reply == Step.WAITING && it.isNotEmpty() }?.let { if (event == null) it else context.getString(R.string.helper_answer, source.sender) + " " + it },
            "$from: \u201c${source.text.replace(Regex("\\s+"), " ").take(160)}\u201d",
        )
        val builder = builder(title, lines.joinToString("\n"), page(card.id, card.id, null))
        if (event != null && card.event == Step.WAITING) {
            // Android lets only a page ask for access to the calendar.
            builder.addAction(action(R.string.helper_yes, if (canWrite()) press(card.id, ADD) else page(card.id, card.id + "a", null)))
            builder.addAction(action(R.string.helper_no, press(card.id, NO)))
        } else if (event != null) builder.addAction(action(R.string.helper_undo, press(card.id, UNDO)))
        // Android shows three buttons at most, and the last one is for quiet.
        val asksAboutEvent = event != null && card.event == Step.WAITING
        if (card.reply == Step.WAITING && !asksAboutEvent) builder.addAction(action(R.string.helper_write, page(card.id, card.id + "w", HelperActivity.WRITE)))
        builder.addAction(action(R.string.helper_quiet, page(card.id, card.id + "q", HelperActivity.QUIET)))
        show(card.id, builder)
    }

    fun tellMissed(cards: List<Card>) = show(MISSED, builder(
        context.getString(R.string.helper_missed, cards.size),
        cards.take(6).joinToString("\n") { card ->
            card.appointment?.takeIf { card.event == Step.WAITING || card.event == Step.DONE }?.let { "${it.title}, ${it.shown()}" } ?: context.getString(R.string.helper_answer, card.source.sender)
        },
        page(null, MISSED, null),
    ))

    fun hush(card: String) = manager.cancel(card, ID)

    private fun builder(title: String, text: String, open: PendingIntent) = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text)).setAutoCancel(true).setContentIntent(open)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)

    /** A locked phone asks for the fingerprint first. */
    private fun action(text: Int, intent: PendingIntent) = NotificationCompat.Action.Builder(0, context.getString(text), intent).setAuthenticationRequired(true).build()

    private fun press(card: String, what: String) = PendingIntent.getBroadcast(
        context, 0, Intent(context, HelperReceiver::class.java).setAction(what).setData(Uri.fromParts("noir-helper", card, null)),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun page(card: String?, id: String, what: String?) = PendingIntent.getActivity(
        context, 0, Intent(context, HelperActivity::class.java).setAction(what ?: Intent.ACTION_VIEW).setData(Uri.fromParts("noir-helper", id, null))
            .putExtra(HelperActivity.CARD, card).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun show(tag: String, builder: NotificationCompat.Builder) {
        try {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.helper_title), NotificationManager.IMPORTANCE_DEFAULT))
            manager.notify(tag, ID, builder.build())
        } catch (refused: RuntimeException) {
            DebugLog.w("Helper", "The notification was not shown", refused)
        }
    }

    internal companion object {
        private const val CHANNEL = "noir_helper"
        private const val ID = 7421
        private const val MISSED = "missed"
        const val ADD = "com.newoether.agora.helper.ADD"
        const val NO = "com.newoether.agora.helper.NO"
        const val UNDO = "com.newoether.agora.helper.UNDO"
    }
}

/** The buttons in the notifications that need no page. */
class HelperReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val card = intent.data?.schemeSpecificPart ?: return
        // Android before version 12 does not ask for the fingerprint by itself.
        if (context.getSystemService(KeyguardManager::class.java).isDeviceLocked) return
        val result = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val service = HelperGate.await(context) ?: return@launch
                when (intent.action) {
                    HelperNotifier.ADD -> { service.helper.accept(card); service.helper.store.load().cards.find { it.id == card }?.let(service::tell) }
                    HelperNotifier.NO -> { service.helper.decline(card); service.hush(card) }
                    HelperNotifier.UNDO -> { service.helper.undo(card); service.hush(card) }
                }
            } catch (failure: Exception) {
                DebugLog.w("Helper", "The button did nothing", failure)
            } finally {
                result.finish()
            }
        }
    }
}
