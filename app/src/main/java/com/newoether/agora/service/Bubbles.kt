package com.newoether.agora.service

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.content.LocusIdCompat
import androidx.core.content.edit
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.newoether.agora.MainActivity
import com.newoether.agora.R

/** A chat in a bubble over other apps, as messengers have it. Android has this since version 11, and the user allows it there too. */
internal object Bubbles {
    private const val PREFIX = "chat:"
    private const val HEIGHT_DP = 640
    private val open = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    val possible get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    private fun stored(context: Context) = context.getSharedPreferences("bubbles", Context.MODE_PRIVATE)
    fun isOn(context: Context) = possible && stored(context).getBoolean("on", false)

    fun set(context: Context, on: Boolean) {
        stored(context).edit { putBoolean("on", on) }
        if (on || !possible) return
        val mine = ShortcutManagerCompat.getDynamicShortcuts(context).map { it.id }.filter { it.startsWith(PREFIX) }
        if (mine.isNotEmpty()) ShortcutManagerCompat.removeLongLivedShortcuts(context, mine)
    }

    /** Whether Android lets NOIR show bubbles at all. */
    fun allowed(context: Context): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        return when {
            !possible || !manager.areNotificationsEnabled() -> false
            Build.VERSION.SDK_INT >= 31 -> manager.isBubblesEnabledCompat() && manager.bubblePreference != NotificationManager.BUBBLE_PREFERENCE_NONE
            else -> @Suppress("DEPRECATION") manager.areBubblesAllowed()
        }
    }

    @RequiresApi(31)
    private fun NotificationManager.isBubblesEnabledCompat() = areBubblesEnabled()

    /** Where the user allows them. */
    fun settings(context: Context): Intent = Intent(Settings.ACTION_APP_NOTIFICATION_BUBBLE_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Reading the chat in its bubble must not take away the notification, because the bubble would go with it. */
    fun shows(conversationId: String) = conversationId in open
    fun opened(conversationId: String) { open += conversationId }
    fun closed(conversationId: String) { open -= conversationId }

    fun intent(context: Context, conversationId: String): Intent = Intent(context, BubbleActivity::class.java).setAction(Intent.ACTION_VIEW)
        .setData(Uri.Builder().scheme("agora").authority("conversation").appendPath(conversationId).build())
        .putExtra(MainActivity.EXTRA_CONVERSATION_ID, conversationId).putExtra(MainActivity.EXTRA_SECOND_WINDOW, true)

    /** Makes the notification of an answer one of a conversation. [now] opens the bubble at once, which Android allows only from the app itself. */
    fun add(context: Context, builder: NotificationCompat.Builder, conversationId: String, name: String, text: String, now: Boolean = false) {
        val icon = IconCompat.createWithResource(context, R.mipmap.ic_noir)
        val agent = Person.Builder().setName(name).setKey("noir").setIcon(icon).setBot(true).build()
        val target = intent(context, conversationId)
        // No title of a chat: other parts of the phone can read a shortcut.
        ShortcutManagerCompat.pushDynamicShortcut(context, ShortcutInfoCompat.Builder(context, PREFIX + conversationId)
            .setShortLabel(name).setIcon(icon).setIntent(target).setPerson(agent).setLongLived(true).setLocusId(LocusIdCompat(PREFIX + conversationId))
            .apply { if (Build.VERSION.SDK_INT >= 33) setExcludedFromSurfaces(ShortcutInfoCompat.SURFACE_LAUNCHER) }.build())
        val opens = PendingIntent.getActivity(context, conversationId.hashCode(), target,
            // Android fills in what a bubble needs.
            PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        builder.setShortcutId(PREFIX + conversationId).setLocusId(LocusIdCompat(PREFIX + conversationId)).setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .addPerson(agent)
            .setStyle(NotificationCompat.MessagingStyle(Person.Builder().setName(context.getString(R.string.bubbles_you)).build()).addMessage(text, System.currentTimeMillis(), agent))
            .setBubbleMetadata(NotificationCompat.BubbleMetadata.Builder(opens, icon).setDesiredHeight(HEIGHT_DP).setAutoExpandBubble(now).setSuppressNotification(now).build())
    }

    /** From the menu of a chat. False if the user has to allow it first. */
    fun show(context: Context, conversationId: String): Boolean {
        set(context, true)
        if (!allowed(context)) return false
        NoirForegroundService.showBubble(context, conversationId)
        return true
    }
}

/** The chat in a bubble: a window of its own, like the second one. */
class BubbleActivity : MainActivity() {
    private val conversation get() = intent?.getStringExtra(EXTRA_CONVERSATION_ID)

    override fun onStart() {
        conversation?.let(Bubbles::opened)
        super.onStart()
    }

    override fun onStop() {
        super.onStop()
        conversation?.let(Bubbles::closed)
    }
}
