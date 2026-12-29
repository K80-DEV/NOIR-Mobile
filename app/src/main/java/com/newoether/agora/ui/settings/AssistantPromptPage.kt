package com.newoether.agora.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.assistant.AssistantPreferences
import com.newoether.agora.assistant.AssistantPrompt
import com.newoether.agora.assistant.ShortPrompt
import com.newoether.agora.data.SystemPromptEntry
import com.newoether.agora.data.repository.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Which prompt the assistant's chats use: the agent's own, a short version of it, or any other. */
@Composable
internal fun AssistantPromptPage(
    preferences: AssistantPreferences,
    settings: SettingsRepository,
    /** Asks the model of the app: rules, then the text. */
    ask: suspend (String, String) -> String,
    onBack: () -> Unit,
) {
    val prompts by settings.systemPrompts.collectAsState()
    val active by settings.activeSystemPromptId.collectAsState()
    val chosen by preferences.settings.collectAsState()
    val main = prompts.find { it.id == active }
    val short = chosen.shortPrompt?.let { made -> prompts.find { it.id == made.id } }
    val selected = chosen.prompt?.takeIf { id -> prompts.any { it.id == id } }
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<SystemPromptEntry?>(null) }
    var draft by rememberSaveable { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val title = stringResource(R.string.assistant_prompt_short_title)

    editing?.let { entry ->
        val isNew = prompts.none { it.id == entry.id }
        BackHandler { editing = null }
        SettingsSecondaryPane {
            SystemPromptEditorPage(entry = entry, isNew = isNew, onBack = { editing = null }, onSave = { name, system, user, assistant ->
                if (isNew) scope.launch { preferences.setPrompt(settings.addSystemPromptAndAwait(name, system, user, assistant, entry.id)) }
                else settings.updateSystemPrompt(entry.id, name, system, user, assistant)
                editing = null
            })
        }
        return
    }

    fun make() {
        if (working || main == null) return
        working = true
        problem = null
        scope.launch {
            try {
                draft = ask(AssistantPrompt.RULES, AssistantPrompt.text(main)).trim()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                problem = failure.localizedMessage ?: failure.javaClass.simpleName
            } finally {
                working = false
            }
        }
    }

    CollapsingSettingsScaffold(title = stringResource(R.string.assistant_prompt), onBack = onBack) {
        SettingsGroupColumn {
            SettingsGroup(items = buildList<@Composable () -> Unit> {
                add {
                    Choice(stringResource(R.string.assistant_prompt_same), length(main), selected == null) { preferences.setPrompt(null) }
                }
                add {
                    val text = when {
                        short != null -> length(short)
                        AssistantPrompt.text(main).length < AssistantPrompt.WORTH_IT -> stringResource(R.string.assistant_prompt_short_enough)
                        else -> stringResource(R.string.assistant_prompt_short_desc)
                    }
                    Choice(
                        stringResource(R.string.assistant_prompt_short), problem ?: text, short != null && selected == short.id, enabled = !working && main != null,
                        action = {
                            if (working) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                            else if (short != null) TextButton({ editing = short }) { Text(stringResource(R.string.provider_edit)) }
                        },
                    ) { if (short == null) make() else preferences.setPrompt(short.id) }
                }
                if (short != null && AssistantPrompt.outdated(chosen.shortPrompt, main)) add {
                    SettingsItem(
                        headlineContent = { Text(stringResource(R.string.assistant_prompt_outdated)) },
                        supportingContent = {
                            Text(stringResource(if (AssistantPrompt.changed(chosen.shortPrompt, short)) R.string.assistant_prompt_outdated_own else R.string.assistant_prompt_outdated_desc))
                        },
                        trailingContent = { TextButton(::make, enabled = !working) { Text(stringResource(R.string.assistant_prompt_renew)) } },
                    )
                }
            })
            SettingsGroup(title = stringResource(R.string.assistant_prompt_own), items = buildList<@Composable () -> Unit> {
                for (entry in prompts) if (entry.id != active && entry.id != short?.id) add {
                    Choice(entry.title, length(entry), selected == entry.id, action = {
                        TextButton({ editing = entry }) { Text(stringResource(R.string.provider_edit)) }
                    }) { preferences.setPrompt(entry.id) }
                }
                add { SettingsAddItem(label = stringResource(R.string.prompts_add), onClick = { editing = SystemPromptEntry(title = "") }) }
            })
            Text(
                stringResource(R.string.assistant_prompt_note), Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(24.dp))
    }

    // Nothing is stored, and nothing replaced, before the user has seen it.
    draft?.let { text ->
        AlertDialog(
            onDismissRequest = { draft = null }, title = { Text(title) },
            text = { OutlinedTextField(text, { draft = it }, Modifier.fillMaxWidth().heightIn(max = 420.dp)) },
            confirmButton = {
                TextButton(enabled = text.isNotBlank() && main != null, onClick = {
                    draft = null
                    if (main != null) scope.launch {
                        val items = AssistantPrompt.items(text, main)
                        val id = if (short == null) settings.addSystemPromptAndAwait(title, items, main.resolvedUserItems, main.resolvedAssistantItems) else {
                            settings.updateSystemPrompt(short.id, short.title, items, short.resolvedUserItems, short.resolvedAssistantItems)
                            short.id
                        }
                        preferences.setShortPrompt(ShortPrompt(id, AssistantPrompt.mark(main), AssistantPrompt.mark(SystemPromptEntry(title = title, systemItems = items))))
                        preferences.setPrompt(id)
                    }
                }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = { TextButton({ draft = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun length(entry: SystemPromptEntry?): String =
    listOfNotNull(entry?.title, stringResource(R.string.assistant_prompt_length, AssistantPrompt.text(entry).length)).joinToString(" · ")

@Composable
private fun Choice(
    title: String, description: String, selected: Boolean, enabled: Boolean = true, action: (@Composable () -> Unit)? = null, onClick: () -> Unit,
) = SettingsItem(
    headlineContent = { Text(title) }, supportingContent = { Text(description) },
    leadingContent = { RadioButton(selected, onClick, Modifier.size(24.dp), enabled = enabled) },
    trailingContent = action?.let { { Row { it() } } },
    modifier = Modifier.clickable(enabled = enabled, onClick = onClick),
)
