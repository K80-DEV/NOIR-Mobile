package com.newoether.agora.ui.tasks

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import com.newoether.agora.data.FoldFeature
import com.newoether.agora.ui.components.UnsavedChangesDialog
import com.newoether.agora.ui.components.rememberBookFold
import com.newoether.agora.ui.fold.foldFeature
import com.newoether.agora.ui.settings.SettingsTwoPaneMinWidth
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.automation.TaskLink
import com.newoether.agora.automation.TaskPlace
import com.newoether.agora.automation.link
import com.newoether.agora.data.local.TaskEntity
import com.newoether.agora.ui.settings.AnimatedActionFab
import com.newoether.agora.ui.settings.CollapsingSettingsLazyScaffold
import com.newoether.agora.ui.settings.GuardedAnimatedContent
import com.newoether.agora.ui.settings.SettingsGroup
import com.newoether.agora.ui.settings.SettingsItem
import com.newoether.agora.viewmodel.ChatViewModel
import com.newoether.agora.viewmodel.deleteTask
import com.newoether.agora.viewmodel.executionSummariesForTask
import com.newoether.agora.viewmodel.getTask
import com.newoether.agora.viewmodel.noirTasks
import com.newoether.agora.viewmodel.runningTaskIds
import com.newoether.agora.viewmodel.tasks
import kotlinx.coroutines.delay
import java.util.UUID

/**
 * Tasks feature root: a saved prompt + model you can run on demand or on a schedule.
 *
 * List ↔ detail is an in-overlay switch driven by [GuardedAnimatedContent] — the SAME transition
 * Settings uses for its sub-pages, so entering the Tasks page and entering a task feel identical.
 * The open task is tracked by ID (not entity) so live Room updates — countdown, run status — flow
 * into the detail page without restarting the transition.
 */
internal fun shouldApplyInitialTaskResolution(
    resolvingTaskId: String,
    openTaskId: String?,
): Boolean = openTaskId == resolvingTaskId

internal fun shouldClearMissingTaskDestination(
    renderedTaskId: String,
    activeTaskId: String?,
    resolvingInitialTaskId: String?,
): Boolean = renderedTaskId == activeTaskId && renderedTaskId != resolvingInitialTaskId

@Composable
internal fun TasksScreen(
    viewModel: ChatViewModel,
    editorSession: TaskEditorSessionViewModel,
    taskListState: LazyListState,
    backHandlingEnabled: Boolean,
    initialTaskId: String? = null,
    onInitialTaskHandled: () -> Unit = {},
    onBack: () -> Unit,
    onOpenConversation: (conversationId: String) -> Unit,
) {
    val tasks by viewModel.tasks.collectAsState()
    // An Activity recreation has no new navigation event, so the in-memory session is the only
    // source that may reopen an editor. A new process has an empty ViewModel and opens the list.
    var openTaskId by remember { mutableStateOf(initialTaskId ?: editorSession.activeTaskId) }
    var resolvingInitialTaskId by remember {
        mutableStateOf(initialTaskId?.takeUnless { it == editorSession.activeTaskId })
    }
    var observedPersistedTaskId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(initialTaskId) {
        val id = initialTaskId ?: return@LaunchedEffect
        if (editorSession.activeTaskId == id) {
            resolvingInitialTaskId = null
            onInitialTaskHandled()
            return@LaunchedEffect
        }
        resolvingInitialTaskId = id
        val initialTask = viewModel.getTask(id)
        if (shouldApplyInitialTaskResolution(id, openTaskId)) {
            if (initialTask != null) {
                editorSession.open(initialTask, isNew = false)
            } else {
                editorSession.clear()
                openTaskId = null
            }
        }
        resolvingInitialTaskId = null
        onInitialTaskHandled()
    }

    LaunchedEffect(tasks, openTaskId) {
        val taskId = openTaskId ?: return@LaunchedEffect
        if (tasks.any { it.id == taskId }) {
            observedPersistedTaskId = taskId
        }
    }

    // Beside the list another task is one tap away, so what is being edited has to be protected here as well.
    var leaving by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun leave(go: () -> Unit) { if (openTaskId != null && editorSession.hasUnsavedChanges) leaving = go else go() }
    leaving?.let { go -> UnsavedChangesDialog(onDiscard = { leaving = null; go() }, onKeepEditing = { leaving = null }) }

    val list: @Composable () -> Unit = {
            TasksListPage(
                viewModel = viewModel,
                tasks = tasks,
                listState = taskListState,
                backHandlingEnabled = backHandlingEnabled,
                onBack = onBack,
                onNewTask = { leave {
                    val server = viewModel.noirTasks.server.value
                    val newTask = TaskEntity(
                        id = UUID.randomUUID().toString(),
                        name = "", prompt = "", cronExpr = "", nextRunAt = 0L,
                        runsOn = if (server != null) TaskPlace.SERVER else TaskPlace.PHONE,
                        serverJson = server?.let { TaskLink(zone = it.zone).encode() },
                    )
                    editorSession.open(newTask, isNew = true)
                    observedPersistedTaskId = null
                    openTaskId = newTask.id
                } },
                onOpenTask = open@{ task ->
                    if (task.runsOn == TaskPlace.OTHER_PHONE || task.id == openTaskId) return@open
                    leave { editorSession.open(task, isNew = false)
                    observedPersistedTaskId = task.id
                    openTaskId = task.id }
                },
            )
    }
    val page: @Composable (String) -> Unit = { taskId ->
        run {
            val task = tasks.firstOrNull { it.id == taskId }
                ?: editorSession.activeTaskSnapshot?.takeIf { snapshot ->
                    snapshot.id == taskId &&
                        (editorSession.isNew || observedPersistedTaskId != taskId)
                }
            if (task == null) {
                when {
                    resolvingInitialTaskId == taskId && openTaskId == taskId -> {
                        // Hold the overlay background until the active initial task is resolved.
                        // Rendering the list here would expose both destinations during return.
                        Box(modifier = Modifier.fillMaxSize())
                    }

                    shouldClearMissingTaskDestination(
                        renderedTaskId = taskId,
                        activeTaskId = openTaskId,
                        resolvingInitialTaskId = resolvingInitialTaskId,
                    ) -> {
                        // GuardedAnimatedContent keeps outgoing destinations composed. Recheck
                        // ownership before changing navigation so a stale slot cannot cancel a
                        // newer target.
                        LaunchedEffect(taskId) {
                            if (
                                shouldClearMissingTaskDestination(
                                    renderedTaskId = taskId,
                                    activeTaskId = openTaskId,
                                    resolvingInitialTaskId = resolvingInitialTaskId,
                                )
                            ) {
                                editorSession.clear()
                                openTaskId = null
                            }
                        }
                    }
                }
            } else if (taskId == openTaskId && editorSession.activeTaskId != taskId) {
                Box(modifier = Modifier.fillMaxSize())
            } else {
                TaskDetailPage(
                    viewModel = viewModel,
                    task = task,
                    editorSession = editorSession,
                    backHandlingEnabled = backHandlingEnabled,
                    onBack = {
                        openTaskId = null
                        editorSession.clear()
                    },
                    onOpenConversation = onOpenConversation,
                )
            }
        }
    }
    TasksPanes(openTaskId, list, page)
}

/** One after the other, or beside each other where there is room for both. */
@Composable
private fun TasksPanes(openTaskId: String?, list: @Composable () -> Unit, page: @Composable (String) -> Unit) {
    val width = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    if (width < SettingsTwoPaneMinWidth || !foldFeature(FoldFeature.TASKS)) {
        GuardedAnimatedContent(targetState = openTaskId, forward = openTaskId != null) { id -> if (id == null) list() else page(id) }
        return
    }
    val fold = rememberBookFold()
    Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Box(Modifier.width(fold?.start ?: (width * 0.4f))) { list() }
        fold?.let { Spacer(Modifier.width(it.end - it.start)) }
        Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
            Crossfade(openTaskId, animationSpec = tween(250), label = "openTask") { id ->
                if (id != null) page(id) else Box(Modifier.fillMaxSize(), Alignment.Center) {
                    Icon(Icons.Rounded.Repeat, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}

// ── List ────────────────────────────────────────────────────────────────────

@Composable
private fun TasksListPage(
    viewModel: ChatViewModel,
    tasks: List<TaskEntity>,
    listState: LazyListState,
    backHandlingEnabled: Boolean,
    onBack: () -> Unit,
    onNewTask: () -> Unit,
    onOpenTask: (TaskEntity) -> Unit,
) {
    val running by viewModel.runningTaskIds.collectAsState()
    val server by viewModel.noirTasks.server.collectAsState()
    val saver = rememberTaskSaver(viewModel)
    var pendingDelete by remember { mutableStateOf<TaskEntity?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            viewModel.noirTasks.refresh()
            delay(REFRESH_MS)
        }
    }

    BackHandler(enabled = backHandlingEnabled) { onBack() }

    CollapsingSettingsLazyScaffold(
        title = stringResource(R.string.tasks),
        onBack = onBack,
        listState = listState,
        floatingActionButton = {
            AnimatedActionFab(stringResource(R.string.task_new_task), Icons.Rounded.Add, onNewTask)
        },
    ) {
        if (tasks.isEmpty()) {
            item(key = "tasks_empty") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 1.dp,
                ) {
                    SettingsItem(
                        headlineContent = {
                            Text(
                                stringResource(R.string.task_empty),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                        supportingContent = {
                            Text(
                                stringResource(R.string.task_empty_desc),
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            )
                        },
                        leadingContent = {
                            Icon(
                                Icons.Rounded.Repeat,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                            )
                        },
                        modifier = Modifier.heightIn(min = 64.dp),
                    )
                }
                Spacer(Modifier.height(STACK_GAP))
            }
        } else {
            items(tasks, key = { it.id }) { task ->
                val executionHistoryFlow = remember(task.id, viewModel) {
                    viewModel.executionSummariesForTask(task.id)
                }
                val executions by executionHistoryFlow.collectAsState(initial = null)
                TaskCard(
                    task = task,
                    isRunning = task.id in running || task.link.task.running,
                    serverKnown = server != null,
                    executionsLoaded = executions != null,
                    lastRunAt = maxOf(executions?.firstOrNull()?.timestamp ?: 0L, ((task.link.task.lastTs ?: 0.0) * 1000).toLong())
                        .takeIf { it > 0L },
                    onClick = { onOpenTask(task) },
                    onRun = { saver.run(task, preservePersistedEnabled = true) },
                    onToggleEnabled = { enabled -> saver.save(task.copy(enabled = enabled)) },
                    onDelete = { pendingDelete = task },
                )
                Spacer(Modifier.height(10.dp))
            }
        }
        item(key = "backups_for_all") {
            Spacer(Modifier.height(24.dp))
            AllTaskBackups(viewModel, saver)
            // The button for a new task lies over the end of the list.
            Spacer(Modifier.height(80.dp))
        }
    }

    pendingDelete?.let { task ->
        val displayName = task.name.ifBlank { stringResource(R.string.task_name_hint) }
        // Identical shape to MessageDeleteDialog — the app's one destructive-confirm style.
        AlertDialog(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.task_delete), fontWeight = FontWeight.Bold) },
            text = { Text(stringResource(R.string.task_delete_confirm, displayName)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteTask(task.id)
                        pendingDelete = null
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

/**
 * Corner treatment for a vertically stacked list of cards — identical to what [SettingsGroup]
 * applies to its items (24dp on the outer edges, 5dp where two cards meet, 2dp between them),
 * so task rows and execution rows read as the same component as every settings card.
 */
internal fun stackedShape(index: Int, count: Int): RoundedCornerShape = when {
    count <= 1 -> RoundedCornerShape(24.dp)
    index == 0 -> RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 5.dp, bottomEnd = 5.dp)
    index == count - 1 -> RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp, bottomStart = 24.dp, bottomEnd = 24.dp)
    else -> RoundedCornerShape(5.dp)
}

internal val STACK_GAP = 2.dp

/** How soon the list shows what the server did. */
private const val REFRESH_MS = 10_000L
