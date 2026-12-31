package com.newoether.agora.ui.chat.bottombar

import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.data.SpeedAverage
import com.newoether.agora.data.Speeds
import com.newoether.agora.ui.components.InfoDialog
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.delay

/** How fast the model of this chat was lately, if the user wants to see it. */
@Composable
internal fun SpeedLine(chat: String) {
    val context = LocalContext.current
    val choice by remember { Speeds.choice(context) }.collectAsState()
    val minutes = choice?.takeIf { it.on }?.minutes ?: return
    val samples by Speeds.samples.collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(samples) {
        while (true) {
            now = System.currentTimeMillis()
            delay(15_000)
        }
    }
    val average = remember(samples, chat, minutes, now) { Speeds.average(samples, chat, minutes, maxOf(now, samples.lastOrNull()?.at ?: 0)) } ?: return
    val locale = LocalConfiguration.current.locales[0]
    var open by remember { mutableStateOf(false) }
    Text(
        text = stringResource(R.string.speed_line, speedText(average.read, locale), speedText(average.write, locale), shareText(average.cachedShare, locale)) +
            average.firstMs?.let { " · TTFT ${secondsText(it, locale)}" }.orEmpty(),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.testTag("speed-line").fillMaxWidth().clickable(role = Role.Button) { open = true }.padding(horizontal = 8.dp, vertical = 6.dp),
    )
    if (open) InfoDialog(title = stringResource(R.string.speed_title), lines = speedDetails(average, minutes, locale), onDismiss = { open = false })
}

@Composable
private fun speedDetails(average: SpeedAverage, minutes: Int, locale: Locale): List<String> = listOfNotNull(
    average.model,
    stringResource(R.string.speed_over, windowText(minutes, locale), average.requests),
    stringResource(R.string.speed_read, speedText(average.read, locale)),
    stringResource(R.string.speed_write, speedText(average.write, locale)),
    stringResource(R.string.speed_cached, shareText(average.cachedShare, locale)),
    average.firstMs?.let { stringResource(R.string.speed_wait, secondsText(it, locale)) },
    when {
        average.allCached -> stringResource(R.string.speed_all_cached)
        average.cacheUnknown -> stringResource(R.string.speed_cache_unknown)
        else -> stringResource(R.string.speed_note)
    },
)

internal fun speedText(perSecond: Double?, locale: Locale): String =
    if (perSecond == null) "—" else NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = if (perSecond < 100) 1 else 0 }.format(perSecond)

private fun secondsText(ms: Long, locale: Locale) = String.format(locale, if (ms < 10_000) "%.1f s" else "%.0f s", ms / 1000.0)

private fun shareText(share: Double?, locale: Locale): String =
    if (share == null) "—" else NumberFormat.getPercentInstance(locale).format(share)

internal fun windowText(minutes: Int, locale: Locale): String = MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.SHORT)
    .format(if (minutes < 60) Measure(minutes, MeasureUnit.MINUTE) else Measure(minutes / 60, MeasureUnit.HOUR))
