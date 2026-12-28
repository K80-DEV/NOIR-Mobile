package com.newoether.agora.ui.meeting

import android.media.MediaPlayer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.meeting.Meeting
import com.newoether.agora.meeting.MeetingShare
import com.newoether.agora.meeting.MeetingState
import com.newoether.agora.meeting.MeetingText
import com.newoether.agora.meeting.Meetings
import com.newoether.agora.meeting.Recording
import com.newoether.agora.meeting.Turn
import com.newoether.agora.meeting.clock
import com.newoether.agora.ui.components.NoirDropdownMenu
import com.newoether.agora.ui.components.NoirDropdownMenuItem
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay

/** Plays the recording from any point of the text. */
private class SoundPlayer(file: File) {
    private val player = runCatching { MediaPlayer().apply { setDataSource(file.path); prepare() } }.getOrNull()
    var playing by mutableStateOf(false)
        private set
    var position by mutableLongStateOf(0)
        private set
    val works get() = player != null

    fun play(from: Long = position) = guarded { it.seekTo(from, MediaPlayer.SEEK_CLOSEST); it.start(); position = from; playing = true }
    fun pause() = guarded { it.pause(); playing = false }
    fun seek(to: Long) = guarded { it.seekTo(to, MediaPlayer.SEEK_CLOSEST); position = to }
    fun look() = guarded { if (playing) { position = it.currentPosition.toLong(); playing = it.isPlaying } }
    fun release() { player?.release() }
    private fun guarded(what: (MediaPlayer) -> Unit) { player?.let { runCatching { what(it) } } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MeetingPage(meetings: Meetings, tools: MeetingTools, meeting: Meeting, onOptions: () -> Unit, onBack: () -> Unit) {
    val working by meetings.working.collectAsState()
    val now = working[meeting.id]
    val recording by meetings.recording.collectAsState()
    val running = recording?.takeIf { it.id == meeting.id }
    val sound = remember(meeting.id, meeting.state, now == null) { if (meeting.state == MeetingState.RECORDING) null else meetings.files.sound(meeting.id) }
    val video = remember(meeting.id, meeting.state, now == null) { if (meeting.state == MeetingState.RECORDING || now != null) null else meetings.files.video(meeting.id) }
    var watching by rememberSaveable { mutableStateOf(false) }
    val player = remember(sound) { sound?.let(::SoundPlayer) }
    DisposableEffect(player) { onDispose { player?.release() } }
    LaunchedEffect(player, player?.playing) { while (player?.playing == true) { player.look(); delay(100) } }
    var search by rememberSaveable { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<MeetingDialog?>(null) }
    val numbered = stringResource(R.string.meeting_speaker)
    val text = remember(meeting, numbered) { MeetingText(meeting) { numbered.format(it) } }
    val date = remember(meeting.created) { DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.SHORT).format(Date(meeting.created)) }
    val fileName = meeting.title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "-").take(80)
    val written = meeting.spoken.isNotEmpty()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column(Modifier.clickable { dialog = MeetingDialog.Title }) {
                        Text(meeting.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(clock(meeting.durationMs), meeting.writtenBy).joinToString(" \u00b7 "), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                actions = {
                    if (written) IconButton(onClick = { search = if (search == null) "" else null }) {
                        if (search == null) Icon(Icons.Rounded.Search, stringResource(R.string.meeting_search)) else Icon(Icons.Rounded.Close, stringResource(R.string.cancel))
                    }
                    IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.meeting_more)) }
                    NoirDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        @Composable fun item(label: Int, onClick: () -> Unit) = NoirDropdownMenuItem(text = { Text(stringResource(label)) }, onClick = { menu = false; onClick() })
                        item(R.string.meeting_rename) { dialog = MeetingDialog.Title }
                        if (written) {
                            item(R.string.meeting_share_markdown) { tools.share("$fileName.md", "text/markdown", MeetingShare.Text(text.markdown(date))) }
                            item(R.string.meeting_share_text) { tools.share("$fileName.txt", "text/plain", MeetingShare.Text(text.plain())) }
                            item(R.string.meeting_share_subtitles) { tools.share("$fileName.srt", "application/x-subrip", MeetingShare.Text(text.subtitles())) }
                        }
                        if (video != null) item(R.string.ears_share_video) { tools.share("$fileName.mp4", "video/mp4", MeetingShare.Sound(video)) }
                        if (sound != null && now == null) {
                            item(R.string.meeting_share_sound) { tools.share("$fileName.${sound.extension}", if (sound.extension == "m4a") "audio/mp4" else "audio/wav", MeetingShare.Sound(sound)) }
                            if (written) item(R.string.meeting_again) { dialog = MeetingDialog.Again }
                            if (written) item(R.string.meeting_delete_sound) { dialog = MeetingDialog.DeleteSound }
                        }
                        item(if (meeting.keep) R.string.meeting_cleanup_allow else R.string.meeting_cleanup_never) { meetings.files.change(meeting.id) { it.copy(keep = !it.keep) } }
                        if (running == null) item(R.string.delete) { dialog = MeetingDialog.Delete }
                    }
                },
            )
        },
        bottomBar = { if (running != null) RecordingBar(running, meetings) else if (player?.works == true && now == null) PlayerBar(player, meeting) },
    ) { inner ->
        Column(Modifier.fillMaxSize().padding(inner).imePadding()) {
            search?.let { value ->
                OutlinedTextField(value, { search = it }, singleLine = true, shape = RoundedCornerShape(24.dp), leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    placeholder = { Text(stringResource(R.string.meeting_search)) }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
            }
            if (now != null || !written) Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    running != null -> Text(meeting.problem?.let { stringResource(R.string.meeting_live_failed, it) } ?: stringResource(R.string.meeting_live_wait))
                    now != null -> {
                        WorkingBar(now)
                        Text(stringResource(R.string.meeting_may_leave), style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(onClick = { meetings.cancel(meeting.id) }) { Text(stringResource(R.string.meeting_interrupt)) }
                    }
                    else -> {
                        if (meeting.state == MeetingState.FAILED) Text(stringResource(R.string.meeting_failed, meeting.problem.orEmpty()), color = MaterialTheme.colorScheme.error)
                        else Text(stringResource(if (meeting.state == MeetingState.DONE) R.string.meeting_nothing_said else R.string.meeting_not_written))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(enabled = sound != null, onClick = { if (meetings.ready(meetings.recognizer())) meetings.write(meeting.id) else onOptions() }) { Text(stringResource(R.string.meeting_write)) }
                            OutlinedButton(onClick = onOptions) { Text(stringResource(R.string.meeting_options)) }
                        }
                    }
                }
            }
            if (video != null) OutlinedButton(onClick = { player?.pause(); watching = true }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) { Text(stringResource(R.string.ears_play_video)) }
            if (written && now == null && meeting.state == MeetingState.FAILED) Text(
                stringResource(R.string.meeting_failed, meeting.problem.orEmpty()), color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp),
            )
            if (written) {
                if (search == null && now == null && running == null) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                    Button(onClick = { tools.ask(fileName, text.markdown(date)) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.meeting_ask)) }
                }
                Turns(meeting, text, running != null, search.orEmpty(), player?.takeIf { it.works && now == null }, Modifier.weight(1f)) { dialog = it }
            }
        }
    }
    if (watching && video != null) VideoDialog(video) { watching = false }
    dialog?.let { MeetingDialogs(meetings, meeting, text, it, onDone = { dialog = null }, onGone = onBack) }
}

/** Inside NOIR, so that no other app gets to see it. */
@Composable
private fun VideoDialog(file: java.io.File, onDone: () -> Unit) = androidx.compose.ui.window.Dialog(onDone, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
    androidx.compose.ui.viewinterop.AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context ->
            // The controls belong to a view of their own, or they would lie under the dialog.
            val frame = android.widget.FrameLayout(context).apply { setBackgroundColor(android.graphics.Color.BLACK) }
            val view = android.widget.VideoView(context)
            frame.addView(view, android.widget.FrameLayout.LayoutParams(-1, -1, android.view.Gravity.CENTER))
            view.setMediaController(android.widget.MediaController(context).apply { setAnchorView(frame) })
            view.setOnPreparedListener { view.start() }
            view.setVideoPath(file.path)
            frame
        },
        onRelease = { frame -> (frame.getChildAt(0) as android.widget.VideoView).stopPlayback() },
    )
}

@Composable
private fun RecordingBar(now: Recording, meetings: Meetings) = Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Rounded.Mic, null, tint = if (now.paused) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
        Text(clock(now.ms), fontFamily = FontFamily.Monospace)
        Text(stringResource(if (now.paused) R.string.meeting_paused else R.string.meeting_recording), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        IconButton(onClick = meetings::mark, enabled = !now.paused) { Icon(Icons.Rounded.Bookmark, stringResource(R.string.meeting_mark)) }
        // If the microphone is taken, the button simply stays as it is.
        IconButton(onClick = { if (now.paused) runCatching { meetings.goOn() } else meetings.pause() }) {
            if (now.paused) Icon(Icons.Rounded.PlayArrow, stringResource(R.string.meeting_go_on)) else Icon(Icons.Rounded.Pause, stringResource(R.string.meeting_pause))
        }
        IconButton(onClick = meetings::stop) { Icon(Icons.Rounded.Stop, stringResource(R.string.meeting_stop), tint = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun PlayerBar(player: SoundPlayer, meeting: Meeting) = Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        FilledIconButton(onClick = { if (player.playing) player.pause() else player.play() }) {
            if (player.playing) Icon(Icons.Rounded.Pause, stringResource(R.string.meeting_pause)) else Icon(Icons.Rounded.PlayArrow, stringResource(R.string.meeting_play))
        }
        Slider(value = player.position.toFloat().coerceIn(0f, meeting.durationMs.toFloat()), onValueChange = { player.seek(it.toLong()) }, valueRange = 0f..maxOf(1f, meeting.durationMs.toFloat()), modifier = Modifier.weight(1f))
        Text(clock(player.position), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
    }
}

/** Everyone gets a colour that is easy to tell from the one before. */
@Composable
internal fun personColor(person: Int): Color {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    return Color.hsl((190f + (person - 1) * 137.5f) % 360f, 0.65f, if (dark) 0.7f else 0.33f)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Turns(meeting: Meeting, text: MeetingText, live: Boolean, search: String, player: SoundPlayer?, modifier: Modifier, onDialog: (MeetingDialog) -> Unit) {
    val all = remember(meeting, search) {
        meeting.turns.withIndex().filter { (_, turn) -> !turn.text.isNullOrBlank() && (search.isBlank() || turn.text.contains(search.trim(), true) || text.name(turn.person)?.contains(search.trim(), true) == true) }
    }
    val state = rememberLazyListState()
    val current by remember(all, player) { derivedStateOf { if (player == null) -1 else all.indexOfLast { it.value.start <= player.position } } }
    LaunchedEffect(current) { if (player?.playing == true && current >= 0 && !state.isScrollInProgress) state.animateScrollToItem(maxOf(0, current - 1)) }
    // Follows what is being said, unless the user is reading something further up.
    LaunchedEffect(all.size, live) { if (live && all.isNotEmpty() && state.layoutInfo.visibleItemsInfo.lastOrNull()?.let { it.index >= all.size - 2 } != false) state.animateScrollToItem(all.size) }
    LazyColumn(modifier.fillMaxWidth(), state, contentPadding = PaddingValues(vertical = 8.dp)) {
        itemsIndexed(all, key = { _, it -> it.index }) { place, (index, turn) ->
            val before = all.getOrNull(place - 1)?.value
            if (meeting.marks.any { it <= turn.start && it > (before?.start ?: -1) || it > turn.start && it <= turn.end && place == all.lastIndex }) Text(
                "\u2605 " + stringResource(R.string.meeting_marked), color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 16.dp),
            )
            TurnRow(turn, text.name(turn.person), current == place && player?.playing == true,
                onPerson = { onDialog(MeetingDialog.Who(index)) }, onText = { player?.play(turn.start) ?: onDialog(MeetingDialog.Edit(index)) }, onLong = { onDialog(MeetingDialog.Edit(index)) })
        }
        item { Text(stringResource(R.string.meeting_edit_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp)) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TurnRow(turn: Turn, name: String?, active: Boolean, onPerson: () -> Unit, onText: () -> Unit, onLong: () -> Unit) = Surface(
    color = if (active) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
) {
    Column(Modifier.combinedClickable(onClick = onText, onLongClick = onLong).padding(horizontal = 8.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                name ?: stringResource(R.string.meeting_nobody), color = turn.person?.let { personColor(it) } ?: MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.labelLarge, modifier = Modifier.clickable(onClick = onPerson).padding(vertical = 4.dp),
            )
            Text(clock(turn.start), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(turn.text.orEmpty(), style = MaterialTheme.typography.bodyLarge)
    }
}
