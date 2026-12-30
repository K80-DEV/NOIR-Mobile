package com.newoether.agora.viewmodel

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether the model stays with a lookup until it is done. That is how it begins. Otherwise it goes on without a slow one,
 * see [Patience], and may answer before the result is there.
 */
internal object Staying {
    private const val KEY = "stay"
    private val state = MutableStateFlow<Boolean?>(null)

    fun on(context: Context): StateFlow<Boolean?> {
        if (state.value == null) state.compareAndSet(null, file(context).getBoolean(KEY, true))
        return state.asStateFlow()
    }

    fun turn(context: Context, on: Boolean) {
        file(context).edit().putBoolean(KEY, on).apply()
        state.value = on
    }

    private fun file(context: Context) = context.applicationContext.getSharedPreferences("noir_waiting", Context.MODE_PRIVATE)
}
