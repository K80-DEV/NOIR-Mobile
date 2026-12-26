package com.newoether.agora.ui.fold

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.assistant.AssistantAnswer
import com.newoether.agora.assistant.AssistantExchange
import com.newoether.agora.assistant.AssistantQuestion
import com.newoether.agora.assistant.lastExchange
import com.newoether.agora.assistant.openQuestion
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.MessageSegment
import com.newoether.agora.model.Participant
import com.newoether.agora.model.ToolExecutionStates
import com.newoether.agora.model.isContextCompact
import com.newoether.agora.api.util.isToolProtocolMessage
import com.newoether.agora.ui.chat.message.toolDisplayName
import com.newoether.agora.ui.chat.message.toolSummary
import com.newoether.agora.viewmodel.ChatViewModel
import kotlinx.coroutines.launch

/** What a chat does right now, short enough for a small screen. */
@Immutable
internal data class LiveChat(
    val exchange: AssistantExchange,
    val steps: List<MessageSegment>,
    val working: Boolean,
    val question: AssistantQuestion?,
)

/** What the AI did since the last message of the user, in the order it happened. */
internal fun liveSteps(messages: List<ChatMessage>): List<MessageSegment> {
    val rows = messages.filterNot { it.isToolProtocolMessage() || it.isContextCompact() }
    val asked = rows.indexOfLast { it.participant == Participant.USER && it.source == null }
    return rows.drop(asked + 1).filter { it.participant != Participant.USER }.flatMap { it.segments.orEmpty() }.filter { it.type == "tool" }
}

@Composable
internal fun rememberLiveChat(viewModel: ChatViewModel): LiveChat {
    val messages by viewModel.messages.collectAsState()
    val working by viewModel.isLoading.collectAsState()
    val id by viewModel.currentConversationId.collectAsState()
    val command by viewModel.shellConfirmation.pendingShellCommand.collectAsState()
    val requests by viewModel.askUser.requests.collectAsState()
    val options = listOf(R.string.assistant_allow, R.string.assistant_always, R.string.assistant_do_not).map { stringResource(it) }
    val exchange = remember(messages) { lastExchange(messages) }
    val steps = remember(messages) { liveSteps(messages) }
    return LiveChat(exchange, steps, working, openQuestion(id, command, requests, options))
}

internal fun ChatViewModel.answer(scope: kotlinx.coroutines.CoroutineScope, question: AssistantQuestion, answer: AssistantAnswer) {
    when (question.kind) {
        AssistantQuestion.Kind.PHONE, AssistantQuestion.Kind.COMMAND -> {
            val choice = answer.choices.singleOrNull() ?: return
            val yes = choice < question.options.lastIndex
            if (question.kind == AssistantQuestion.Kind.PHONE && yes && choice == 1) {
                scope.launch { settings.phoneUseStore.setConfirmClaim(false) }
            }
            shellConfirmation.resolve(question.id, yes)
        }
        else -> askUser.submit(question.id, answer.choices.mapNotNull(question.options::getOrNull), answer.text)
    }
}

/** One thing the AI did or does: "Web search · weather in Berlin". */
@Composable
internal fun LiveStep(step: MessageSegment, running: Boolean, modifier: Modifier = Modifier, lines: Int = 1) {
    val name = toolDisplayName(step)
    val summary = toolSummary(step)
    val failed = step.toolState == ToolExecutionStates.FAILED
    val colors = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            running -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            failed -> Icon(Icons.Rounded.Close, null, Modifier.size(18.dp), tint = colors.error)
            else -> Icon(Icons.Rounded.Check, null, Modifier.size(18.dp), tint = colors.primary)
        }
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(name) }
                if (summary.isNotBlank() && summary != name) append("  $summary")
            },
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = if (running) colors.onSurface else colors.onSurfaceVariant,
            maxLines = lines, overflow = TextOverflow.Ellipsis,
        )
    }
}
