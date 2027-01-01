package com.newoether.agora.ui.chat.message

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.ui.chat.GenerationActivityDot
import com.newoether.agora.ui.fold.ChatFace
import com.newoether.agora.ui.fold.ChatMood
import com.newoether.agora.ui.fold.Feeling
import com.newoether.agora.ui.fold.chatFaceHeight
import com.newoether.agora.ui.fold.showsChatFace
import com.newoether.agora.viewmodel.RunningJobs

/** The answer has ended, but a command of it goes on and the model comes back with its result. So the dot keeps breathing. */
@Composable
internal fun BackgroundCommandNote(runId: String?) {
    val running by RunningJobs.runs.collectAsState()
    if (runId == null || runId !in running) return
    Row(
        Modifier.padding(start = 4.dp, top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showsChatFace()) ChatFace(ChatMood.WORKS, Feeling.CALM, chatFaceHeight()) else GenerationActivityDot()
        Text(
            stringResource(R.string.tool_background_job_running_default),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
