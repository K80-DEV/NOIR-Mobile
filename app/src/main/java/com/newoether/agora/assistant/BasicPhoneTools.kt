package com.newoether.agora.assistant

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Whether Low Context Mode also keeps the basic phone tools. Off until the user turns it on, because they take up room. */
internal object BasicPhoneTools {
    private const val KEY = "basics"
    private val state = MutableStateFlow<Boolean?>(null)

    fun on(context: Context): StateFlow<Boolean?> {
        if (state.value == null) state.compareAndSet(null, file(context).getBoolean(KEY, false))
        return state.asStateFlow()
    }

    fun turn(context: Context, on: Boolean) {
        file(context).edit().putBoolean(KEY, on).apply()
        state.value = on
    }

    private fun file(context: Context) = context.applicationContext.getSharedPreferences("noir_low_context", Context.MODE_PRIVATE)
}
