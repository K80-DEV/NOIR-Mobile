package com.newoether.agora.applock

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import com.newoether.agora.AskNoirActivity
import com.newoether.agora.ShareIngressActivity
import com.newoether.agora.assistant.AssistActivity
import com.newoether.agora.sync.noir.NoirSignInActivity
import com.newoether.agora.widget.QuickStartActivity

/**
 * Puts [AppLockActivity] over every screen of NOIR while it is locked. The screen below keeps its state, for example a
 * text that is not sent yet. It becomes invisible when it is left, so nothing flashes up on the way back.
 */
internal class AppLockGuard(private val lock: AppLock) : Application.ActivityLifecycleCallbacks {
    /** These show nothing. They only pass on what another app sent, to a screen that is covered. */
    private fun guards(activity: Activity) = activity !is AppLockActivity && activity !is AskNoirActivity &&
        activity !is ShareIngressActivity && activity !is AssistActivity && activity !is NoirSignInActivity &&
        activity !is QuickStartActivity && activity !is com.newoether.agora.ears.EarsTrustActivity &&
        // On the background screen, with nothing but the names of apps. A lock there would stop the AI.
        activity !is com.newoether.agora.phone.PhoneHomeActivity

    override fun onActivityStarted(activity: Activity) {
        if (!guards(activity)) return
        val locked = lock.shown()
        hideInAppSwitcher(activity, lock.settings.value.enabled)
        cover(activity, locked)
        if (locked) activity.startActivity(AppLockActivity.over(activity))
    }

    override fun onActivityStopped(activity: Activity) {
        if (!guards(activity)) return
        lock.hidden()
        if (lock.settings.value.enabled) cover(activity, true)
    }

    private fun cover(activity: Activity, covered: Boolean) {
        val alpha = if (covered) 0f else 1f
        activity.window.decorView.alpha = alpha
        // Dialogs are windows of their own.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WindowInspector.getGlobalWindowViews().filter { it.activity() === activity }.forEach { it.alpha = alpha }
        }
    }

    private tailrec fun Context.activity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.activity()
        else -> null
    }

    private fun View.activity(): Activity? = context.activity()

    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    companion object {
        /** Older Androids can only do that together with forbidding screenshots. */
        fun hideInAppSwitcher(activity: Activity, hide: Boolean) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                activity.setRecentsScreenshotEnabled(!hide)
            } else if (hide) {
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            } else {
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }
}
