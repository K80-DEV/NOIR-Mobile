package com.newoether.agora.ui.tasks

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.automation.TaskPlace
import com.newoether.agora.automation.hasSchedule
import com.newoether.agora.automation.phoneDelayMs
import com.newoether.agora.data.local.TaskEntity
import com.newoether.agora.ui.components.AgoraDropdownMenu
import com.newoether.agora.ui.components.AgoraDropdownMenuItem
import com.newoether.agora.ui.motion.MotionAwareCircularProgressIndicator
import kotlinx.coroutines.delay

/** What the task is, when it runs, and how it went. Its switch only turns the schedule on and off. */
@Composable
internal fun TaskCard(
    task: TaskEntity,
    isRunning: Boolean,
    serverKnown: Boolean,
    executionsLoaded: Boolean,
    lastRunAt: Long?,
    onClick: () -> Unit,
    onRun: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val listedOnly = task.runsOn == TaskPlace.OTHER_PHONE
    val scheduled = task.enabled && task.hasSchedule()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(scheduled) {
        while (scheduled) {
            now = System.currentTimeMillis()
            delay(CLOCK_MS)
        }
    }
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
    ) {
        Column(Modifier.padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        task.name.ifBlank { stringResource(R.string.task_name_hint) },
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        if (scheduled) scheduleInWords(task.cronExpr, task.runAt) else stringResource(R.string.task_schedule_manual),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (scheduled) MaterialTheme.colorScheme.primary else quiet,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!listedOnly && task.hasSchedule()) Switch(task.enabled, onToggleEnabled, Modifier.padding(start = 12.dp))
            }
            if (task.prompt.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(task.prompt, Modifier.padding(end = 8.dp), color = quiet, style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        listOfNotNull(
                            taskPlaceLabel(task, serverKnown),
                            // The planned time, also when the phone would step in later.
                            if (scheduled && task.nextRunAt > 0L) nextRun(task.nextRunAt - task.phoneDelayMs, now) else null,
                            when {
                                isRunning -> null
                                !executionsLoaded -> stringResource(R.string.loading_label)
                                lastRunAt != null -> stringResource(R.string.task_last_run_at, nearTime(lastRunAt, now))
                                else -> stringResource(R.string.task_never_run)
                            },
                        ).joinToString("\n"),
                        style = MaterialTheme.typography.labelMedium, color = quiet,
                    )
                }
                if (isRunning) {
                    MotionAwareCircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.task_running), Modifier.padding(12.dp), color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelLarge)
                } else {
                    if (!listedOnly) TextButton(onClick = onRun) {
                        Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.task_run_now))
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Rounded.MoreVert, stringResource(R.string.more), tint = quiet)
                        }
                        AgoraDropdownMenu(menuOpen, { menuOpen = false }, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                            AgoraDropdownMenuItem(
                                text = {
                                    Text(stringResource(if (listedOnly) R.string.task_remove_from_list else R.string.task_delete),
                                        color = MaterialTheme.colorScheme.error)
                                },
                                leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = MaterialTheme.colorScheme.error) },
                                onClick = { menuOpen = false; onDelete() },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** "In 5 minutes" needs no second hand. */
private const val CLOCK_MS = 15_000L
