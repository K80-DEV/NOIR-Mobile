package com.newoether.agora.viewmodel

import androidx.lifecycle.viewModelScope
import com.newoether.agora.AgoraApplication
import com.newoether.agora.automation.TaskServerException
import com.newoether.agora.data.local.TaskEntity
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Task automation reached through the chat view model.
 *
 * The Tasks UI needs the same app-scoped TaskManager the generation pipeline drives, so these stay
 * thin accessors instead of a second source of task state. They live beside the view model rather
 * than inside it because task CRUD is not part of a chat turn.
 */
internal val ChatViewModel.tasks: StateFlow<List<TaskEntity>> get() = taskManager.tasks

internal val ChatViewModel.runningTaskIds: StateFlow<Set<String>> get() = taskManager.runningTaskIds

internal fun ChatViewModel.executionSummariesForTask(taskId: String) =
    taskManager.executionSummariesForTask(taskId)

internal suspend fun ChatViewModel.getTask(taskId: String) = taskManager.getTask(taskId)

/** The NOIR server that shares its tasks with this phone. */
internal val ChatViewModel.noirTasks
    get() = getApplication<AgoraApplication>().requireContainer().noirTasks

internal val ChatViewModel.taskModels
    get() = getApplication<AgoraApplication>().requireContainer().taskModels

/** [onDone] gets null when the task was saved. */
internal fun ChatViewModel.saveTask(
    task: TaskEntity,
    cloudAllowed: Boolean = false,
    onDone: (TaskServerException?) -> Unit = ::showTaskProblem,
) {
    viewModelScope.launch { onDone(problemOf { taskManager.saveTask(task, cloudAllowed) }) }
}

internal fun ChatViewModel.deleteTask(taskId: String) {
    viewModelScope.launch { showTaskProblem(problemOf { taskManager.deleteTask(taskId) }) }
}

internal suspend fun problemOf(block: suspend () -> Unit): TaskServerException? = try {
    block()
    null
} catch (failure: TaskServerException) {
    failure
}

internal fun ChatViewModel.showTaskProblem(problem: TaskServerException?) {
    problem?.message?.let { emitSnackbar(it) }
}

internal fun ChatViewModel.runTaskNow(
    task: TaskEntity,
    preservePersistedEnabled: Boolean = true,
    cloudAllowed: Boolean = false,
    onServerProblem: (TaskServerException) -> Unit = ::showTaskProblem,
) = taskManager.runNow(task, preservePersistedEnabled, cloudAllowed, onServerProblem)
