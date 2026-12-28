package com.newoether.agora.ui.chat

import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BubbleChart
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.newoether.agora.R
import com.newoether.agora.service.BubbleActivity
import com.newoether.agora.service.Bubbles
import com.newoether.agora.ui.components.NoirDropdownMenuItem

/** Opens this chat in a bubble. The first time, Android has to allow it. */
@Composable
internal fun BubbleMenuItem(conversationId: String?, enabled: Boolean, onDone: () -> Unit) {
    if (!Bubbles.possible || conversationId == null || LocalActivity.current is BubbleActivity) return
    val context = LocalContext.current
    NoirDropdownMenuItem(
        text = { Text(stringResource(R.string.bubbles_open)) },
        leadingIcon = { Icon(Icons.Rounded.BubbleChart, null) },
        enabled = enabled,
        onClick = {
            onDone()
            if (!Bubbles.show(context, conversationId)) {
                Toast.makeText(context, R.string.bubbles_allow, Toast.LENGTH_LONG).show()
                runCatching { context.startActivity(Bubbles.settings(context)) }
            }
        },
    )
}
