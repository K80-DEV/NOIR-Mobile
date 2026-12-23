package com.newoether.agora.ui.tasks

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Label
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.automation.TaskPlace
import com.newoether.agora.automation.link
import com.newoether.agora.automation.zone
import com.newoether.agora.data.local.TaskEntity
import com.newoether.agora.ui.chat.ChatDeleteConfirmDialog
import com.newoether.agora.ui.chat.ChatDeleteDialogPhase
import com.newoether.agora.ui.components.SystemPromptPickerDialog
import com.newoether.agora.viewmodel.executionSummariesForTask
import com.newoether.agora.viewmodel.runningTaskIds
import com.newoether.agora.ui.components.clearFocusOnTap
import com.newoether.agora.ui.components.rememberUnsavedChangesBack
import com.newoether.agora.ui.settings.AnimatedActionFab
import com.newoether.agora.ui.settings.CollapsingSettingsLazyScaffold
import com.newoether.agora.ui.settings.SettingsGroup
import com.newoether.agora.ui.settings.SettingsItem
import com.newoether.agora.viewmodel.ChatViewModel
import kotlinx.coroutines.flow.distinctUntilChanged

internal fun taskExecutionHistoryForPresentation(
    previewPhase: TaskHistoryPreviewPhase,
    retained: List<com.newoether.agora.automation.TaskManager.ExecutionSummary>?,
    live: List<com.newoether.agora.automation.TaskManager.ExecutionSummary>?,
): List<com.newoether.agora.automation.TaskManager.ExecutionSummary>? =
    if (previewPhase == TaskHistoryPreviewPhase.RETURNING && retained != null) {
        retained
    } else {
        live ?: retained
    }

// ── Detail ──────────────────────────────────────────────────────────────────

/**
 * Task editor, structured as three Settings-style groups — Details / Schedule / Execution log —
 * so a task reads top-to-bottom as "what it says, when it fires, what it did". Everything a run
 * depends on lives above the log; nothing is hidden behind a dialog except the model list.
 */
@Composable
internal fun TaskDetailPage(
    viewModel: ChatViewModel,
    task: TaskEntity,
    editorSession: TaskEditorSessionViewModel,
    backHandlingEnabled: Boolean,
    onBack: () -> Unit,
    onOpenConversation: (conversationId: String) -> Unit,
) {
    val running by viewModel.runningTaskIds.collectAsState()
    val customProviders by viewModel.settings.customProviders.collectAsState()
    val systemPrompts by viewModel.settings.systemPrompts.collectAsState()
    val activeSystemPromptId by viewModel.settings.activeSystemPromptId.collectAsState()

    val name = editorSession.name
    val prompt = editorSession.prompt
    val cronExpr = editorSession.cronExpr
    val runAt = editorSession.runAt
    val scheduleEditorMode = editorSession.scheduleEditorMode
    val enabled = editorSession.enabled
    val isNew = editorSession.isNew
    var showSystemPromptPicker by remember { mutableStateOf(false) }
    var showPromptDialog by remember { mutableStateOf(false) }
    var executionToDelete by remember(task.id) { mutableStateOf<com.newoether.agora.automation.TaskManager.ExecutionSummary?>(null) }
    val executionDeleteId = executionToDelete?.conversation?.id
    var executionDeletePhase by remember(executionDeleteId) {
        mutableStateOf(ChatDeleteDialogPhase.CONFIRM)
    }
    LaunchedEffect(executionDeleteId, executionDeletePhase) {
        if (executionDeleteId == null || executionDeletePhase != ChatDeleteDialogPhase.PENDING) {
            return@LaunchedEffect
        }
        withFrameNanos { }
        val accepted = viewModel.deleteConversation(executionDeleteId) { deleted ->
            if (executionToDelete?.conversation?.id == executionDeleteId) {
                if (deleted) executionToDelete = null
                else executionDeletePhase = ChatDeleteDialogPhase.FAILED
            }
        }
        if (!accepted) executionDeletePhase = ChatDeleteDialogPhase.FAILED
    }
    val savedListIndex = remember(task.id) { editorSession.detailListIndex }
    val savedListOffset = remember(task.id) { editorSession.detailListOffset }
    val previewPhase = editorSession.historyPreview.phase
    val retainedExecutionSnapshot = editorSession.executionHistoryFor(task.id)
    val executionHistoryFlow = remember(task.id, viewModel) {
        viewModel.executionSummariesForTask(task.id)
    }
    val liveExecutionSnapshot by executionHistoryFlow.collectAsState(initial = null)
    val executionSnapshot = taskExecutionHistoryForPresentation(
        previewPhase = previewPhase,
        retained = retainedExecutionSnapshot,
        live = liveExecutionSnapshot,
    )
    val executions = executionSnapshot.orEmpty()
    val executionsLoaded = executionSnapshot != null
    // History arrives after the first frame, so a saved position the list cannot honour yet gets
    // clamped and then corrected once the rows exist, which is the visible upward jump. A fresh
    // entry therefore starts at the top; only a retained snapshot (returning from a preview, where
    // the full list composes immediately) restores the saved position.
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = if (retainedExecutionSnapshot != null) savedListIndex else 0,
        initialFirstVisibleItemScrollOffset =
            if (retainedExecutionSnapshot != null) savedListOffset else 0,
    )
    val focusManager = LocalFocusManager.current

    val isRunning = task.id in running || task.link.task.running
    val saver = rememberTaskSaver(viewModel)

    val cronValid = isScheduleDraftValid(scheduleEditorMode, cronExpr)
    val isComplete = name.isNotBlank() && prompt.isNotBlank() && cronValid

    fun current() = checkNotNull(editorSession.current(task))

    // Save calls onBack directly; only back navigation goes through the unsaved-changes guard.
    val guardedBack = rememberUnsavedChangesBack(
        hasUnsavedChanges = editorSession.hasUnsavedChanges,
        onBack = onBack,
        enabled = backHandlingEnabled,
    )

    LaunchedEffect(task.id, previewPhase, liveExecutionSnapshot) {
        val latest = liveExecutionSnapshot ?: return@LaunchedEffect
        if (previewPhase != TaskHistoryPreviewPhase.RETURNING) {
            editorSession.retainExecutionHistory(task.id, latest)
        }
    }

    LaunchedEffect(task.id, listState) {
        snapshotFlow {
            listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
        }
            .distinctUntilChanged()
            .collect { (index, offset) -> editorSession.updateScroll(index, offset) }
    }

    // Only a user drag dismisses the keyboard. The list also scrolls on its own to bring a newly
    // focused field into view, and treating that scroll as a dismissal dropped focus (and the
    // cursor) the moment the prompt field was tapped.
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) focusManager.clearFocus()
        }
    }

    CollapsingSettingsLazyScaffold(
        title = name.ifBlank { stringResource(if (isNew) R.string.task_new else R.string.task_edit) },
        onBack = guardedBack,
        modifier = Modifier.clearFocusOnTap(),
        listState = listState,
        floatingActionButton = {
            // What was typed comes first. After that the button starts the task.
            if (editorSession.hasUnsavedChanges || isNew) AnimatedActionFab(
                label = stringResource(R.string.task_save),
                icon = Icons.Rounded.Save,
                onClick = { saver.save(current(), onSaved = onBack) },
                enabled = isComplete,
            ) else AnimatedActionFab(
                label = stringResource(if (isRunning) R.string.task_running else R.string.task_run_now),
                icon = Icons.Rounded.PlayArrow,
                onClick = { saver.run(current(), preservePersistedEnabled = false) },
                enabled = isComplete && !isRunning,
                loading = isRunning,
            )
        },
    ) {
        item {
            SettingsGroup(
                title = stringResource(R.string.task_section_details),
                items = listOfNotNull<@Composable () -> Unit>(
                    {
                        TaskLabeledField(
                            label = stringResource(R.string.task_name),
                            icon = Icons.Rounded.Label,
                            value = name,
                            onValueChange = editorSession::updateName,
                            placeholder = stringResource(R.string.task_name_hint),
                            singleLine = true,
                        )
                    },
                    {
                        TaskPromptRow(prompt) { showPromptDialog = true }
                    },
                    // The server has its own system prompt.
                    if (editorSession.runsOn == TaskPlace.SERVER) null else ({
                        TaskSystemPromptRow(editorSession.systemPromptId, systemPrompts, activeSystemPromptId) {
                            showSystemPromptPicker = true
                        }
                    }),
                ),
            )
            Spacer(Modifier.height(24.dp))
        }

        item {
            ScheduleGroup(
                cronExpr = cronExpr,
                runAt = runAt,
                onScheduleChange = editorSession::updateSchedule,
                editorMode = scheduleEditorMode,
                onEditorModeChange = editorSession::updateScheduleEditorMode,
                enabled = enabled,
                onEnabledChange = editorSession::updateEnabled,
                zone = current().zone,
            )
            val zone = current().zone
            if (zone.rawOffset != java.util.TimeZone.getDefault().rawOffset || zone.dstSavings != java.util.TimeZone.getDefault().dstSavings) {
                Text(
                    stringResource(R.string.task_server_zone, zone.id),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            Spacer(Modifier.height(24.dp))
        }

        item {
            TaskPlacementGroup(viewModel, editorSession)
            Spacer(Modifier.height(24.dp))
        }

        task.link.task.takeIf { it.lastTs != null }?.let { there ->
            item {
                SettingsGroup(title = stringResource(R.string.task_server_last), items = listOf {
                    SettingsItem(
                        headlineContent = { Text(formatDateTime((checkNotNull(there.lastTs) * 1000).toLong())) },
                        supportingContent = { Text(listOfNotNull(there.lastModel, there.lastResult).joinToString("\n")) },
                        leadingContent = { Icon(Icons.Rounded.History, null, tint = MaterialTheme.colorScheme.primary) },
                    )
                })
                Spacer(Modifier.height(24.dp))
            }
        }

        item {
            Text(
                stringResource(R.string.task_execution_log),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
        if (!executionsLoaded) {
            items(TASK_HISTORY_PLACEHOLDERS, key = { "task_detail_history_loading_$it" }) { index ->
                TaskHistorySkeleton(index, historyFade())
                if (index < TASK_HISTORY_PLACEHOLDERS - 1) Spacer(Modifier.height(STACK_GAP))
            }
        } else if (executions.isEmpty()) {
            item(key = "task_detail_history_empty") {
                Surface(
                    modifier = historyFade().fillMaxWidth(),
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 1.dp,
                ) {
                    SettingsItem(
                        headlineContent = {
                            Text(
                                stringResource(R.string.task_no_executions),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                        supportingContent = {
                            Text(
                                stringResource(R.string.task_no_executions_desc),
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            )
                        },
                        leadingContent = {
                            Icon(
                                Icons.Rounded.History,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                            )
                        },
                        modifier = Modifier.heightIn(min = 64.dp),
                    )
                }
            }
        } else if (executions.isNotEmpty()) {
            itemsIndexed(executions, key = { _, e -> e.conversation.id }) { index, execution ->
                ExecutionRow(
                    modifier = historyFade(),
                    execution = execution,
                    customProviders = customProviders,
                    shape = stackedShape(index, executions.size),
                    onClick = {
                        editorSession.updateScroll(
                            listState.firstVisibleItemIndex,
                            listState.firstVisibleItemScrollOffset,
                        )
                        editorSession.retainExecutionHistory(task.id, executions)
                        onOpenConversation(execution.conversation.id)
                    },
                    menuEnabled = !isRunning,
                    onDelete = { executionToDelete = execution },
                )
                if (index < executions.lastIndex) Spacer(Modifier.height(STACK_GAP))
            }
        }
        item(key = "task_detail_fab_spacing") {
            Spacer(Modifier.height(80.dp))
        }
    }

    if (showPromptDialog) {
        TaskPromptDialog(
            initial = prompt,
            onSave = {
                editorSession.updatePrompt(it)
                showPromptDialog = false
            },
            onDismiss = { showPromptDialog = false },
        )
    }

    if (showSystemPromptPicker) {
        SystemPromptPickerDialog(
            settings = viewModel.settings,
            initialSelectedId = editorSession.systemPromptId,
            selectionKey = editorSession.systemPromptId,
            onSave = {
                editorSession.updateSystemPromptId(it)
                showSystemPromptPicker = false
            },
            onDismiss = { showSystemPromptPicker = false },
        )
    }
    executionToDelete?.let {
        ChatDeleteConfirmDialog(
            phase = executionDeletePhase,
            onConfirm = {
                if (executionDeletePhase != ChatDeleteDialogPhase.PENDING) {
                    executionDeletePhase = ChatDeleteDialogPhase.PENDING
                }
            },
            onDismiss = {
                if (executionDeletePhase != ChatDeleteDialogPhase.PENDING) executionToDelete = null
            },
        )
    }
}

internal fun formatDateTime(millis: Long): String =
    java.text.DateFormat.getDateTimeInstance(
        java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT
    ).format(java.util.Date(millis))
