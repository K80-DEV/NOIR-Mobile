package com.newoether.agora.phone

import com.newoether.agora.service.AppForegroundTracker

/** Whether an app that the AI opens goes beside NOIR, so that the user can watch. Set by the window that has room for it. */
internal object PhoneBeside {
    @Volatile var wanted = false

    /** Only from the chat. The assistant's panel works in the app that is already open. */
    fun now(): Boolean = wanted && AppForegroundTracker.isInForeground
}
