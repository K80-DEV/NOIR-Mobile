package com.newoether.agora.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.automation.LongTasks

/** Asks for the work that the AI should finish by itself. */
@Composable
internal fun LongTaskDialog(onStart: (goal: String, steps: Int, hours: Int) -> Unit, onDismiss: () -> Unit) {
    var goal by rememberSaveable { mutableStateOf("") }
    var steps by rememberSaveable { mutableStateOf("") }
    var hours by rememberSaveable { mutableStateOf("") }
    val mostSteps = limit(steps, LongTasks.MOST_STEPS)
    val mostHours = limit(hours, LongTasks.MOST_HOURS)
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.long_task), fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.long_task_desc), style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = goal, onValueChange = { goal = it.take(LongTasks.GOAL_CHARS) },
                    label = { Text(stringResource(R.string.long_task_goal)) },
                    placeholder = { Text(stringResource(R.string.long_task_goal_hint)) },
                    minLines = 3, maxLines = 8, modifier = Modifier.fillMaxWidth(),
                )
                Text(stringResource(R.string.long_task_ask_after), style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    LimitField(steps, stringResource(R.string.long_task_steps), mostSteps == null, "1\u2013${LongTasks.MOST_STEPS}", Modifier.weight(1f)) { steps = it }
                    LimitField(hours, stringResource(R.string.long_task_hours), mostHours == null, "1\u2013${LongTasks.MOST_HOURS}", Modifier.weight(1f)) { hours = it }
                }
                Text(stringResource(R.string.long_task_no_limit), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(
                enabled = goal.isNotBlank() && mostSteps != null && mostHours != null,
                onClick = { onStart(goal, checkNotNull(mostSteps), checkNotNull(mostHours)) },
            ) { Text(stringResource(R.string.long_task_start)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.provider_cancel)) } },
    )
}

/** 0 without a limit, null if it is not possible. */
private fun limit(typed: String, most: Int): Int? = if (typed.isEmpty()) 0 else typed.toIntOrNull()?.takeIf { it in 1..most }

@Composable
private fun LimitField(value: String, label: String, wrong: Boolean, range: String, modifier: Modifier, onChange: (String) -> Unit) =
    OutlinedTextField(
        value = value, onValueChange = { typed -> onChange(typed.filter(Char::isDigit).take(4)) },
        label = { Text(label) }, isError = wrong, supportingText = { Text(range) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = modifier,
    )
