package com.newoether.agora.ui.meeting

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.newoether.agora.R
import com.newoether.agora.data.SpeechRecognitionConfig
import com.newoether.agora.data.SpeechRecognitionSettings
import com.newoether.agora.meeting.Meeting
import com.newoether.agora.meeting.MeetingShare
import com.newoether.agora.meeting.MeetingState
import com.newoether.agora.meeting.Meetings
import com.newoether.agora.meeting.Recording
import com.newoether.agora.meeting.Stage
import com.newoether.agora.meeting.Working
import com.newoether.agora.meeting.clock
import com.newoether.agora.meeting.label
import com.newoether.agora.ui.group.Hint
import com.newoether.agora.ui.settings.CollapsingSettingsScaffold
import com.newoether.agora.ui.settings.SettingsGroup
import com.newoether.agora.ui.settings.SettingsGroupColumn
import com.newoether.agora.ui.settings.SettingsItem
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.flow.StateFlow

/** What the screens need from the rest of the app. */
internal class MeetingTools(
    val settings: StateFlow<SpeechRecognitionSettings>,
    val savedKey: (provider: String) -> String?,
    val saveRecognizer: (SpeechRecognitionConfig) -> Unit,
    val microphone: (String) -> Unit,
    /** The generation of the chip in a Pixel. Null on other phones. */
    val tensor: () -> String?,
    val ask: (title: String, transcript: String) -> Unit,
    val share: (name: String, type: String, content: MeetingShare) -> Unit,
)

private const val LIST = ""
private const val OPTIONS = "options"

@Composable
internal fun MeetingScreens(meetings: Meetings, tools: MeetingTools, onClose: () -> Unit) {
    var page by rememberSaveable { mutableStateOf(LIST) }
    val all by meetings.files.meetings.collectAsState()
    val meeting = all.find { it.id == page }
    LaunchedEffect(Unit) { meetings.cleanUp() }
    BackHandler(enabled = page != LIST) { page = LIST }
    when {
        page == OPTIONS -> MeetingOptionsPage(meetings, tools, onBack = { page = LIST })
        meeting != null -> MeetingPage(meetings, tools, meeting, onOptions = { page = OPTIONS }, onBack = { page = LIST })
        else -> MeetingListPage(meetings, tools, all, onOpen = { page = it }, onBack = onClose)
    }
}

@Composable
private fun MeetingListPage(meetings: Meetings, tools: MeetingTools, all: List<Meeting>, onOpen: (String) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val recording by meetings.recording.collectAsState()
    val working by meetings.working.collectAsState()
    val options by meetings.options.collectAsState()
    val settings by tools.settings.collectAsState()
    // A finished download makes a model ready.
    val models by meetings.models.status.collectAsState()
    val recognizer = remember(options, settings, models) { meetings.recognizer(options, settings)?.takeIf(meetings::ready) }
    var telling by rememberSaveable { mutableStateOf(false) }
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    val denied = stringResource(R.string.meeting_no_microphone)
    fun begin() {
        problem = null
        try { meetings.record() } catch (e: IOException) { problem = e.message ?: denied }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { given -> if (given) begin() else problem = denied }
    fun record() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) begin()
        else permission.launch(Manifest.permission.RECORD_AUDIO)
    }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { meetings.add(it) } }

    CollapsingSettingsScaffold(title = stringResource(R.string.meeting_title), onBack = onBack) {
        SettingsGroupColumn {
            val now = recording
            if (now != null) {
                RecordingCard(now, meetings) { problem = it }
                all.find { it.id == now.id }?.takeIf { (options.live || now.notes) && recognizer != null }?.let { meeting ->
                    SettingsGroup(title = stringResource(R.string.meeting_live), items = listOf {
                        Entry(Icons.Rounded.RecordVoiceOver, R.string.meeting_live_open, meeting.problem ?: meeting.spoken.lastOrNull()?.text ?: stringResource(R.string.meeting_live_wait)) { onOpen(now.id) }
                    })
                }
            }
            else SettingsGroup(title = stringResource(R.string.meeting_new), items = listOf(
                { Entry(Icons.Rounded.Mic, R.string.meeting_record, stringResource(R.string.meeting_record_desc)) { if (options.told) record() else telling = true } },
                { Entry(Icons.Rounded.AudioFile, R.string.meeting_import, stringResource(R.string.meeting_import_desc)) { file.launch(arrayOf("audio/*", "video/*", "application/ogg")) } },
                {
                    Entry(Icons.Rounded.Tune, R.string.meeting_options, recognizer?.let { stringResource(R.string.meeting_written_by, it.name) } ?: stringResource(R.string.meeting_choose_first)) { onOpen(OPTIONS) }
                },
            ))
            problem?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp)) }
            val saved = all.filter { it.state != MeetingState.RECORDING }
            if (saved.isNotEmpty()) SettingsGroup(title = stringResource(R.string.meeting_yours), items = saved.map { meeting -> { MeetingRow(meeting, working[meeting.id]) { onOpen(meeting.id) } } })
            else Hint(stringResource(R.string.meeting_intro))
        }
    }
    if (telling) AlertDialog(
        onDismissRequest = { telling = false },
        title = { Text(stringResource(R.string.meeting_consent_title)) },
        text = { Text(stringResource(R.string.meeting_consent)) },
        confirmButton = { TextButton(onClick = { telling = false; meetings.change { it.copy(told = true) }; record() }) { Text(stringResource(R.string.meeting_consent_yes)) } },
        dismissButton = { TextButton(onClick = { telling = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
internal fun Entry(icon: androidx.compose.ui.graphics.vector.ImageVector, title: Int, desc: String?, onClick: () -> Unit) = SettingsItem(
    headlineContent = { Text(stringResource(title)) }, supportingContent = desc?.let { { Text(it) } },
    leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) }, modifier = Modifier.clickable(onClick = onClick),
)

@Composable
private fun MeetingRow(meeting: Meeting, working: Working?, onOpen: () -> Unit) = SettingsItem(
    headlineContent = { Text(meeting.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
    supportingContent = {
        Column {
            val date = remember(meeting.created) { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(meeting.created)) }
            val people = if (meeting.people.isEmpty()) null else pluralStringResource(R.plurals.meeting_people, meeting.people.size, meeting.people.size)
            Text(listOfNotNull(date, clock(meeting.durationMs), people).joinToString(" \u00b7 "))
            when {
                working != null -> WorkingBar(working)
                meeting.state == MeetingState.FAILED -> Text(stringResource(R.string.meeting_stopped), color = MaterialTheme.colorScheme.error)
                meeting.state == MeetingState.WAITING -> Text(stringResource(R.string.meeting_not_written))
            }
        }
    },
    leadingContent = {
        if (meeting.state == MeetingState.FAILED && working == null) Icon(Icons.Rounded.ErrorOutline, null, tint = MaterialTheme.colorScheme.error)
        else Icon(Icons.Rounded.RecordVoiceOver, null, tint = MaterialTheme.colorScheme.primary)
    },
    modifier = Modifier.clickable(onClick = onOpen),
)

@Composable
internal fun WorkingBar(working: Working) = Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text(stringResource(working.stage.label), color = MaterialTheme.colorScheme.primary)
    if (working.stage == Stage.PREPARING || working.stage == Stage.FINISHING) LinearProgressIndicator(Modifier.fillMaxWidth())
    else LinearProgressIndicator({ working.done }, Modifier.fillMaxWidth())
}

/** What runs may be a recording, or the assistant that writes along. */
@Composable
internal fun titleOf(now: Recording): String = when {
    now.paused -> stringResource(R.string.meeting_paused)
    now.notes -> stringResource(R.string.ears_on_notes, com.newoether.agora.data.AgentName.current ?: "Noir")
    else -> stringResource(R.string.meeting_recording)
}

@Composable
private fun RecordingCard(now: Recording, meetings: Meetings, onProblem: (String) -> Unit) = Surface(
    shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
) {
    Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(titleOf(now), style = MaterialTheme.typography.titleMedium)
        val size by animateFloatAsState(if (now.paused) 0.55f else 0.55f + 0.45f * now.level, label = "level")
        Box(Modifier.size(96.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(96.dp).scale(size).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.3f), CircleShape))
            Icon(Icons.Rounded.Mic, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
        }
        Text(clock(now.ms), style = MaterialTheme.typography.displaySmall, fontFamily = FontFamily.Monospace)
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            FilledTonalIconButton(onClick = meetings::mark, enabled = !now.paused, modifier = Modifier.size(56.dp)) { Icon(Icons.Rounded.Bookmark, stringResource(R.string.meeting_mark)) }
            FilledIconButton(onClick = meetings::stop, modifier = Modifier.size(72.dp), colors = IconButtonDefaults.filledIconButtonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError)) {
                Icon(Icons.Rounded.Stop, stringResource(R.string.meeting_stop), Modifier.size(32.dp))
            }
            FilledTonalIconButton(
                onClick = { if (now.paused) try { meetings.goOn() } catch (e: IOException) { onProblem(e.message.orEmpty()) } else meetings.pause() }, modifier = Modifier.size(56.dp),
            ) { if (now.paused) Icon(Icons.Rounded.PlayArrow, stringResource(R.string.meeting_go_on)) else Icon(Icons.Rounded.Pause, stringResource(R.string.meeting_pause)) }
        }
        Text(
            if (now.marks > 0) pluralStringResource(R.plurals.meeting_marks, now.marks, now.marks) else stringResource(R.string.meeting_recording_hint),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
