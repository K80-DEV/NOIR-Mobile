package com.newoether.agora.widget

import android.app.Activity
import android.app.ActivityOptions
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.RemoteViews
import com.newoether.agora.MainActivity
import com.newoether.agora.R
import kotlinx.coroutines.flow.MutableStateFlow

/** What a widget asks for. It stays inside of this process, so another app cannot turn on the microphone with it. */
internal object QuickStart {
    enum class Kind { ASK, VOICE }

    val wanted = MutableStateFlow<Kind?>(null)
}

/** Not exported. Shows nothing and passes the tap on. */
class QuickStartActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        QuickStart.wanted.value = if (intent.action == VOICE) QuickStart.Kind.VOICE else QuickStart.Kind.ASK
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    internal companion object {
        const val ASK = "dev.k80.noir.ASK"
        const val VOICE = "dev.k80.noir.VOICE"
    }
}

/** Two buttons for the home screen: write a question, or say it. It shows nothing from the chats. */
open class AskNoirWidget : AppWidgetProvider() {
    /** Null lets Android decide. */
    internal open val display: Int? = null

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val views = RemoteViews(context.packageName, R.layout.widget_ask)
        views.setOnClickPendingIntent(R.id.widget_ask, open(context, QuickStartActivity.ASK))
        views.setOnClickPendingIntent(R.id.widget_voice, open(context, QuickStartActivity.VOICE))
        manager.updateAppWidget(ids, views)
    }

    private fun open(context: Context, action: String): PendingIntent = PendingIntent.getActivity(
        context, display ?: 0,
        Intent(context, QuickStartActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        display?.let { ActivityOptions.makeBasic().setLaunchDisplayId(it).toBundle() },
    )
}

/** For the outer screen of a Galaxy Z Flip. Samsung numbers it 1, and NOIR stays there instead of asking to unfold. */
class AskNoirCoverWidget : AskNoirWidget() {
    override val display: Int get() = 1
}

/** Off also removes them from the list of widgets that Android offers. */
internal fun setWidgetsOffered(context: Context, offered: Boolean) {
    val state = if (offered) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    for (widget in listOf(AskNoirWidget::class.java, AskNoirCoverWidget::class.java)) {
        val component = ComponentName(context, widget)
        if (context.packageManager.getComponentEnabledSetting(component) != state) {
            context.packageManager.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
        }
    }
}
