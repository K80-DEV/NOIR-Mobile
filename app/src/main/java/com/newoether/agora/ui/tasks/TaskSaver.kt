package com.newoether.agora.ui.tasks

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.newoether.agora.R
import com.newoether.agora.automation.ServerModel
import com.newoether.agora.automation.runsOnPhone
import com.newoether.agora.data.decodeModelList
import com.newoether.agora.data.local.TaskEntity
import com.newoether.agora.viewmodel.ChatViewModel
import com.newoether.agora.viewmodel.noirTasks
import com.newoether.agora.viewmodel.problemOf
import com.newoether.agora.viewmodel.runTaskNow
import com.newoether.agora.viewmodel.saveTask
import com.newoether.agora.viewmodel.showTaskProblem
import com.newoether.agora.viewmodel.taskModels
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Saves tasks and backup lists. Asks once before a cloud model may take over from a local one: the phone and the
 * server each remember the answer for their own tasks.
 */
internal class TaskSaver(
    private val viewModel: ChatViewModel,
    private val launch: (suspend () -> Unit) -> Unit,
    private val question: (((Boolean) -> Unit)?) -> Unit,
) {
    fun save(task: TaskEntity, onSaved: () -> Unit = {}) = agree(phoneAsks = { asksHere(task) }) { allowed, retry ->
        viewModel.saveTask(task, allowed) { problem ->
            if (problem == null) onSaved() else if (!retry(problem.cloudQuestion)) viewModel.showTaskProblem(problem)
        }
    }

    fun run(task: TaskEntity, preservePersistedEnabled: Boolean) = agree(phoneAsks = { asksHere(task) }) { allowed, retry ->
        viewModel.runTaskNow(task, preservePersistedEnabled, allowed) { problem ->
            if (!retry(problem.cloudQuestion)) viewModel.showTaskProblem(problem)
        }
    }

    fun savePhoneBackups(models: List<String>) = agree(phoneAsks = { viewModel.taskModels.needsConsent(null, models) }) { _, _ ->
        launch { viewModel.settings.settingsManager.taskBackups.save(models) }
    }

    fun saveServerBackups(models: List<ServerModel>) = agree(phoneAsks = { false }) { allowed, retry ->
        launch {
            val problem = problemOf { viewModel.noirTasks.saveBackups(models, allowed) }
            if (problem != null && !retry(problem.cloudQuestion)) viewModel.showTaskProblem(problem)
        }
    }

    private suspend fun asksHere(task: TaskEntity): Boolean {
        if (!task.runsOnPhone) return false
        val listed = task.backupModels?.let(::decodeModelList) ?: viewModel.settings.settingsManager.taskBackups.models.first()
        return viewModel.taskModels.needsConsent(task.modelId, listed)
    }

    /** [step] calls its second argument when the server asks. The question then leads to a second attempt. */
    private fun agree(phoneAsks: suspend () -> Boolean, step: (Boolean, (Boolean) -> Boolean) -> Unit) = launch {
        fun ask(yes: () -> Unit) = question { agreed -> question(null); if (agreed) yes() }
        fun attempt() = step(false) { asked -> if (asked) ask { step(true) { false } }; asked }
        if (phoneAsks()) ask {
            launch {
                viewModel.settings.settingsManager.taskBackups.allowCloud()
                attempt()
            }
        } else {
            attempt()
        }
    }
}

@Composable
internal fun rememberTaskSaver(viewModel: ChatViewModel): TaskSaver {
    val scope = rememberCoroutineScope()
    var question by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
    question?.let { answer ->
        AlertDialog(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            onDismissRequest = { answer(false) },
            title = { Text(stringResource(R.string.task_cloud_title), fontWeight = FontWeight.Bold) },
            text = { Text(stringResource(R.string.task_cloud_text)) },
            confirmButton = { TextButton(onClick = { answer(true) }) { Text(stringResource(R.string.task_cloud_allow)) } },
            dismissButton = { TextButton(onClick = { answer(false) }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    return remember(viewModel) {
        TaskSaver(viewModel, launch = { block -> scope.launch { block() } }, question = { question = it })
    }
}
