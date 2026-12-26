package com.newoether.agora.ui.meeting

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.meeting.Meeting
import com.newoether.agora.meeting.MeetingText
import com.newoether.agora.meeting.Meetings
import com.newoether.agora.meeting.oneLine

internal sealed interface MeetingDialog {
    data object Title : MeetingDialog
    data object Delete : MeetingDialog
    data object DeleteSound : MeetingDialog
    data object Again : MeetingDialog
    data class Edit(val turn: Int) : MeetingDialog
    data class Who(val turn: Int) : MeetingDialog
}

@Composable
internal fun MeetingDialogs(meetings: Meetings, meeting: Meeting, text: MeetingText, dialog: MeetingDialog, onDone: () -> Unit, onGone: () -> Unit) {
    val id = meeting.id
    when (dialog) {
        MeetingDialog.Title -> TextDialog(R.string.meeting_rename, meeting.title, 1, onDone) { value -> value.oneLine(Meeting.TITLE_LENGTH).takeIf { it.isNotEmpty() }?.let { title -> meetings.files.change(id) { it.copy(title = title) } } }
        is MeetingDialog.Edit -> {
            val turn = remember { meeting.turns.getOrNull(dialog.turn) }
            TextDialog(R.string.meeting_edit_text, turn?.text.orEmpty(), 4, onDone) { value -> turn?.let { meetings.rewrite(id, it.start, it.text.orEmpty(), value) } }
        }
        MeetingDialog.Delete -> Confirm(R.string.meeting_delete_title, R.string.meeting_delete_text, R.string.delete, onDone) { onGone(); meetings.delete(id) }
        MeetingDialog.DeleteSound -> Confirm(R.string.meeting_delete_sound, R.string.meeting_delete_sound_text, R.string.delete, onDone) { meetings.deleteSound(id); onGone() }
        MeetingDialog.Again -> AgainDialog(meetings, meeting, onDone)
        is MeetingDialog.Who -> WhoDialog(meetings, meeting, text, dialog.turn, onDone)
    }
}

@Composable
private fun Confirm(title: Int, text: Int, yes: Int, onDone: () -> Unit, onYes: () -> Unit) = AlertDialog(
    onDismissRequest = onDone, title = { Text(stringResource(title)) }, text = { Text(stringResource(text)) },
    confirmButton = { TextButton(onClick = { onDone(); onYes() }) { Text(stringResource(yes), color = MaterialTheme.colorScheme.error) } },
    dismissButton = { TextButton(onClick = onDone) { Text(stringResource(R.string.cancel)) } },
)

@Composable
private fun TextDialog(title: Int, start: String, lines: Int, onDone: () -> Unit, onSave: (String) -> Unit) {
    var value by remember { mutableStateOf(start) }
    AlertDialog(
        onDismissRequest = onDone, title = { Text(stringResource(title)) },
        text = { OutlinedTextField(value, { value = it }, minLines = lines, maxLines = 12, singleLine = lines == 1, modifier = Modifier.fillMaxWidth()) },
        confirmButton = { TextButton(onClick = { onSave(value); onDone() }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDone) { Text(stringResource(R.string.cancel)) } },
    )
}

/** A second try with what the options say now, and with the number of people, which helps the most if voices were mixed up. */
@Composable
private fun AgainDialog(meetings: Meetings, meeting: Meeting, onDone: () -> Unit) {
    var people by remember { mutableStateOf(meeting.expected?.toString().orEmpty()) }
    AlertDialog(
        onDismissRequest = onDone, title = { Text(stringResource(R.string.meeting_again)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.meeting_again_text, meetings.recognizer()?.name ?: stringResource(R.string.meeting_nobody)))
                OutlinedTextField(people, { value -> people = value.filter(Char::isDigit).take(2) }, label = { Text(stringResource(R.string.meeting_how_many)) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton(onClick = { onDone(); meetings.again(meeting.id, people.toIntOrNull()?.takeIf { it in 1..32 }) }) { Text(stringResource(R.string.meeting_write)) } },
        dismissButton = { TextButton(onClick = onDone) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Names someone everywhere, says that two are the same, or corrects only this one passage. */
@Composable
private fun WhoDialog(meetings: Meetings, meeting: Meeting, text: MeetingText, turn: Int, onDone: () -> Unit) {
    // While NOIR writes along, a passage can move but its beginning stays.
    val start = remember { meeting.turns.getOrNull(turn)?.start }
    val person = meeting.turns.getOrNull(turn)?.person
    val current = meeting.people.find { it.id == person }
    var name by remember { mutableStateOf(current?.name.orEmpty()) }
    val known = remember { person != null && meetings.files.prints(meeting.id)[person] != null }
    var remember by remember { mutableStateOf(current?.voice != null) }
    /** Whether to change everything this person said, or only this passage. */
    var everywhere by remember { mutableStateOf(current != null) }
    /** 0 is a new person. */
    var other by remember { mutableStateOf<Int?>(null) }
    AlertDialog(
        onDismissRequest = onDone, title = { Text(stringResource(R.string.meeting_who)) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (current != null) {
                    OutlinedTextField(name, { name = it.take(Meeting.NAME_LENGTH); other = null }, label = { Text(stringResource(R.string.meeting_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    if (current.heard) Text(stringResource(R.string.meeting_heard_name), style = MaterialTheme.typography.bodySmall)
                    if (known) Row(Modifier.fillMaxWidth().clickable { remember = !remember }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(remember, { remember = it })
                        Column { Text(stringResource(R.string.meeting_remember)); Text(stringResource(R.string.meeting_remember_desc), style = MaterialTheme.typography.bodySmall) }
                    }
                }
                Text(stringResource(R.string.meeting_is_other), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                for (one in meeting.people.filter { it.id != person }) Pick(text.name(one.id).orEmpty(), other == one.id) { other = if (other == one.id) null else one.id }
                Pick(stringResource(R.string.meeting_new_person), other == 0) { other = if (other == 0) null else 0; everywhere = false }
                if (other != null && other != 0 && current != null) {
                    Pick(stringResource(R.string.meeting_everywhere, text.name(person).orEmpty()), everywhere) { everywhere = true }
                    Pick(stringResource(R.string.meeting_only_here), !everywhere) { everywhere = false }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val target = other
                when {
                    target == null -> if (person != null) meetings.name(meeting.id, person, name, remember && known)
                    target != 0 && everywhere && person != null -> meetings.same(meeting.id, person, target)
                    else -> start?.let { meetings.other(meeting.id, it, target.takeIf { it != 0 }) }
                }
                onDone()
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDone) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Pick(label: String, chosen: Boolean, onClick: () -> Unit) = Row(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
    RadioButton(chosen, onClick)
    Text(label)
}
