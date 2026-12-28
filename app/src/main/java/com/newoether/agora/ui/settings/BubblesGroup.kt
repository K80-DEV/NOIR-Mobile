package com.newoether.agora.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BubbleChart
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.newoether.agora.R
import com.newoether.agora.service.Bubbles

/** Answers as bubbles over other apps. Older versions of Android do not have them. */
@Composable
internal fun BubblesGroup() {
    if (!Bubbles.possible) return
    val context = LocalContext.current
    var on by remember { mutableStateOf(Bubbles.isOn(context)) }
    var allowed by remember { mutableStateOf(Bubbles.allowed(context)) }
    LifecycleResumeEffect(Unit) {
        allowed = Bubbles.allowed(context)
        onPauseOrDispose { }
    }
    fun change(to: Boolean) { Bubbles.set(context, to); on = to }
    SettingsGroup(title = stringResource(R.string.bubbles_title), items = buildList {
        add {
            SettingsItem(
                headlineContent = { Text(stringResource(R.string.bubbles_title)) },
                supportingContent = { Text(stringResource(R.string.bubbles_desc)) },
                leadingContent = { Icon(Icons.Rounded.BubbleChart, null, tint = MaterialTheme.colorScheme.primary) },
                trailingContent = { Switch(on, ::change) },
                modifier = Modifier.clickable { change(!on) },
            )
        }
        if (on && allowed != Bubbles.Allowed.ALL) add {
            SettingsItem(
                headlineContent = { Text(stringResource(if (allowed == Bubbles.Allowed.SOME) R.string.bubbles_some else R.string.bubbles_blocked)) },
                leadingContent = { Icon(Icons.Rounded.Warning, null, tint = MaterialTheme.colorScheme.error) },
                modifier = Modifier.clickable { runCatching { context.startActivity(Bubbles.settings(context)) } },
            )
        }
    })
}
