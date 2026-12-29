package com.newoether.agora.ui.settings

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.data.FoldSettingsStore
import com.newoether.agora.profile.Person
import com.newoether.agora.profile.ProfileFields
import com.newoether.agora.profile.ProfileKeys
import com.newoether.agora.profile.ProfileService
import com.newoether.agora.profile.people
import com.newoether.agora.profile.text
import com.newoether.agora.ui.icons.VoiceWaveformIcon
import com.newoether.agora.viewmodel.ChatViewModel
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

private enum class ProfilePage { AGENT, USER, SENDING, PEOPLE, FACE, VOICE }

/** The agent, the user, and the people around the user. The web page has the same three parts. */
@Composable
internal fun SettingsProfilePage(service: ProfileService, viewModel: ChatViewModel, onBack: () -> Unit) =
    ProfilePages(service.profiles.fields.collectAsState().value, service::save, viewModel.settings.settingsManager.foldables, onBack) { SettingsVoicePage(viewModel, it) }

@Composable
internal fun ProfilePages(
    stored: ProfileFields?, save: (Map<String, JsonElement>) -> Unit, faces: FoldSettingsStore, onBack: () -> Unit, voice: @Composable (() -> Unit) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf<ProfilePage?>(null) }
    var person by rememberSaveable { mutableStateOf<String?>(null) }
    val back = {
        when {
            person != null -> person = null
            open == ProfilePage.FACE || open == ProfilePage.VOICE -> open = ProfilePage.AGENT
            else -> open = null
        }
    }
    BackHandler(open != null, back)
    val fields = stored ?: return
    val put = { key: String, text: String -> save(mapOf(key to JsonPrimitive(text))) }
    when (open) {
        null -> ProfileScaffold(R.string.profile_title, onBack) {
            SettingsGroup(items = listOf(
                { ProfileEntryItem(R.string.profile_agent, fields.text(ProfileKeys.AGENT_NAME).ifEmpty { stringResource(R.string.profile_agent_desc) }, Icons.Rounded.SmartToy) { open = ProfilePage.AGENT } },
                { ProfileEntryItem(R.string.profile_user, fields.text(ProfileKeys.USER_NAME).ifEmpty { stringResource(R.string.profile_user_desc) }, Icons.Rounded.Person) { open = ProfilePage.USER } },
                { ProfileEntryItem(R.string.sending_title, stringResource(R.string.sending_desc), Icons.Rounded.EditNote) { open = ProfilePage.SENDING } },
                { ProfileEntryItem(R.string.profile_people, stringResource(R.string.profile_people_desc), Icons.Rounded.Group) { open = ProfilePage.PEOPLE } },
            ))
            ProfileHint(R.string.profile_note)
        }
        ProfilePage.AGENT -> ProfileScaffold(R.string.profile_agent, back) {
            ProfileText(fields, ProfileKeys.AGENT_NAME, R.string.profile_name, needed = true, put = put)
            PronounField(fields.text(ProfileKeys.AGENT_PRONOUNS)) { put(ProfileKeys.AGENT_PRONOUNS, it) }
            ProfileText(fields, ProfileKeys.AGENT_PERSONALITY, R.string.profile_personality, R.string.profile_personality_hint, put = put)
            SettingsGroup(items = listOf(
                { ProfileEntryItem(R.string.fold_face, null, Icons.Rounded.Face) { open = ProfilePage.FACE } },
                { ProfileEntryItem(R.string.settings_voice, null, VoiceWaveformIcon) { open = ProfilePage.VOICE } },
            ))
        }
        ProfilePage.USER -> ProfileScaffold(R.string.profile_user, back) {
            ProfileText(fields, ProfileKeys.USER_NAME, R.string.profile_name, put = put)
            ProfileText(fields, ProfileKeys.USER_CALL, R.string.profile_call, R.string.profile_call_hint, put = put)
            PronounField(fields.text(ProfileKeys.USER_PRONOUNS)) { put(ProfileKeys.USER_PRONOUNS, it) }
            ProfileText(fields, ProfileKeys.USER_LANGUAGES, R.string.profile_languages, put = put)
            ProfileText(fields, ProfileKeys.USER_ZONE, R.string.profile_zone, example = java.time.ZoneId.systemDefault().id, put = put)
            ProfileText(fields, ProfileKeys.USER_HOURS, R.string.profile_hours, R.string.profile_hours_hint, put = put)
            ProfileText(fields, ProfileKeys.USER_STYLE, R.string.profile_style, R.string.profile_style_hint, put = put)
            ProfileText(fields, ProfileKeys.USER_EXAMPLES, R.string.profile_examples, R.string.profile_examples_hint, put = put)
            ProfileText(fields, ProfileKeys.USER_NOTES, R.string.profile_notes, R.string.profile_notes_hint, put = put)
        }
        ProfilePage.SENDING -> ProfileScaffold(R.string.sending_title, back) { SendingRules(fields, save) }
        ProfilePage.PEOPLE -> {
            val id = person
            if (id != null) PersonPage(fields.people().firstOrNull { it.id == id } ?: Person(id, ""), save, back)
            else ProfileScaffold(R.string.profile_people, back) {
                SettingsGroup(items = fields.people().map<Person, @Composable () -> Unit> { each -> {
                    SettingsItem(
                        headlineContent = { Text(each.name) },
                        supportingContent = listOf(each.who, each.pronouns).filter { it.isNotEmpty() }.joinToString().ifEmpty { null }?.let { { Text(it) } },
                        leadingContent = { Icon(Icons.Rounded.Person, null, tint = MaterialTheme.colorScheme.primary) },
                        modifier = Modifier.clickable { person = each.id },
                    )
                } } + { ProfileEntryItem(R.string.profile_person_add, null, Icons.Rounded.Add) { person = ProfileKeys.newPerson() } })
                ProfileHint(R.string.profile_people_note)
            }
        }
        ProfilePage.FACE -> SettingsFacePage(faces, back)
        ProfilePage.VOICE -> voice(back)
    }
}

@Composable
private fun ProfileScaffold(@StringRes title: Int, onBack: () -> Unit, content: @Composable () -> Unit) =
    CollapsingSettingsScaffold(title = stringResource(title), onBack = onBack) {
        SettingsGroupColumn { Column(verticalArrangement = Arrangement.spacedBy(14.dp)) { content() } }
        Spacer(Modifier.height(24.dp))
    }

@Composable
internal fun ProfileHint(@StringRes text: Int) = Text(
    stringResource(text), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
private fun ProfileEntryItem(@StringRes title: Int, description: String?, icon: ImageVector, onClick: () -> Unit) = SettingsItem(
    headlineContent = { Text(stringResource(title)) }, supportingContent = description?.let { { Text(it) } },
    leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) }, modifier = Modifier.clickable(onClick = onClick),
)

@Composable
private fun ProfileText(
    fields: ProfileFields, key: String, @StringRes label: Int, @StringRes hint: Int? = null, example: String? = null, needed: Boolean = false, put: (String, String) -> Unit,
) = SavedText(fields.text(key), ProfileKeys.LIMITS.getValue(key), label, hint, example, needed) { put(key, it) }

/**
 * Text that is stored a moment after the last key, and at once when the page closes. A change from another device is
 * shown unless the user is in the middle of typing here.
 */
@Composable
internal fun SavedText(
    stored: String, most: Int, @StringRes label: Int, @StringRes hint: Int? = null, example: String? = null, needed: Boolean = false, lines: Boolean = false,
    onSave: (String) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf(stored) }
    var known by rememberSaveable { mutableStateOf(stored) }
    val save by rememberUpdatedState(onSave)
    LaunchedEffect(stored) {
        if (text == known) text = stored
        known = if (text.trim() == stored) text else stored
    }
    val mayStore = { text != known && !(needed && text.isBlank()) }
    LaunchedEffect(text) {
        if (!mayStore()) return@LaunchedEffect
        delay(SAVE_MS)
        known = text
        save(text)
    }
    DisposableEffect(Unit) { onDispose { if (mayStore()) save(text) } }
    val long = most >= 1000 || lines
    OutlinedTextField(
        value = text,
        // An emoji can be two characters; the limit counts it as one, so this is never too long.
        onValueChange = { text = it.take(most) },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(label)) },
        placeholder = example?.let { { Text(it) } },
        supportingText = hint?.let { { Text(stringResource(it)) } },
        isError = needed && text.isBlank(),
        singleLine = !long, minLines = if (long) 3 else 1, maxLines = if (long) 12 else 1,
        keyboardOptions = KeyboardOptions(capitalization = if (long) KeyboardCapitalization.Sentences else KeyboardCapitalization.Words),
    )
}

/** The usual ones, or the user's own words. */
@Composable
private fun PronounField(stored: String, onSave: (String) -> Unit) {
    val usual = listOf(
        "" to stringResource(R.string.profile_pronouns_none), "she/her" to stringResource(R.string.profile_pronouns_she), "he/him" to stringResource(R.string.profile_pronouns_he),
        "they/them" to stringResource(R.string.profile_pronouns_they), "any pronouns" to stringResource(R.string.profile_pronouns_any), OWN to stringResource(R.string.profile_pronouns_own),
    )
    var own by rememberSaveable { mutableStateOf(false) }
    val key = if (own || usual.none { it.first == stored }) OWN else stored
    Column {
        SettingsGroup(items = listOf({
            SpeechDropdownItem(
                title = stringResource(R.string.profile_pronouns), description = stringResource(R.string.profile_pronouns_desc), icon = Icons.Rounded.Person,
                selectedLabel = usual.first { it.first == key }.second, options = usual, selectedKey = key,
                onSelect = { own = it == OWN; if (it != OWN) onSave(it) },
            )
        }))
        if (key == OWN) SavedText(stored, 60, R.string.profile_pronouns, onSave = onSave)
    }
}

@Composable
private fun PersonPage(person: Person, save: (Map<String, JsonElement>) -> Unit, onBack: () -> Unit) {
    // All parts are stored together, so the newest of each is kept here until the stored one has them.
    var now by remember(person.id) { mutableStateOf(person) }
    LaunchedEffect(person) { if (person.name.isNotEmpty()) now = person }
    val change = { new: Person -> now = new; if (new.name.isNotBlank()) save(mapOf(new.id to new.json())) }
    var asking by rememberSaveable { mutableStateOf(false) }
    ProfileScaffold(R.string.profile_people, onBack) {
        SavedText(person.name, 80, R.string.profile_name, needed = true) { change(now.copy(name = it)) }
        SavedText(person.nicknames, 200, R.string.profile_nicknames, R.string.profile_nicknames_hint) { change(now.copy(nicknames = it)) }
        SavedText(person.who, 120, R.string.profile_who, R.string.profile_who_hint) { change(now.copy(who = it)) }
        PronounField(now.pronouns) { change(now.copy(pronouns = it)) }
        SavedText(person.notes, 2000, R.string.profile_notes) { change(now.copy(notes = it)) }
        if (person.name.isNotEmpty()) TextButton(onClick = { asking = true }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
    }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text(stringResource(R.string.profile_person_delete, person.name)) },
        confirmButton = { TextButton(onClick = { save(mapOf(person.id to JsonNull)); onBack() }) { Text(stringResource(R.string.delete)) } },
        dismissButton = { TextButton(onClick = { asking = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

private const val OWN = "*"
private const val SAVE_MS = 600L
