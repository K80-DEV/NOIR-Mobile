package com.newoether.agora.viewmodel

import android.content.Context
import androidx.annotation.StringRes
import com.newoether.agora.R
import com.newoether.agora.util.SnackbarEvent
import com.newoether.agora.api.GenerationError
import com.newoether.agora.api.SpendingPeriod
import com.newoether.agora.data.SpendingGuard
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** An amount without a currency, because the prices can be in any. */
internal fun amountText(amount: Double, locale: Locale = Locale.getDefault()): String = NumberFormat.getNumberInstance(locale).apply {
    minimumFractionDigits = 2
    maximumFractionDigits = if (amount > 0 && amount < 0.1) 4 else 2
}.format(amount)

@StringRes
internal fun GenerationError.SpendingLimit.textId(): Int =
    if (period == SpendingPeriod.DAY) R.string.spending_stopped_day else R.string.spending_stopped_month

internal fun GenerationError.SpendingLimit.text(context: Context): String =
    context.getString(textId(), amountText(spent), amountText(limit))

/** Tells about a limit while the app is open. At most once a day for each. */
internal fun spendingNotices(context: Context): Flow<SnackbarEvent> = SpendingGuard.notices.map {
    val text = if (it.period == SpendingPeriod.DAY) R.string.spending_told_day else R.string.spending_told_month
    SnackbarEvent(context.getString(text, amountText(it.spent), amountText(it.limit)))
}
