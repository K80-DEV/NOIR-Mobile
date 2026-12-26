package com.newoether.agora.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.data.FaceColor
import com.newoether.agora.data.FaceKind
import com.newoether.agora.data.FoldSettings
import com.newoether.agora.ui.fold.CharacterFile
import com.newoether.agora.ui.fold.FaceCharacter
import com.newoether.agora.ui.fold.LocalFoldSettings
import com.newoether.agora.ui.fold.NoirFace
import com.newoether.agora.ui.fold.characterName
import com.newoether.agora.ui.fold.saveFacePicture
import com.newoether.agora.viewmodel.VoiceChatPhase
import com.newoether.agora.viewmodel.VoiceChatUiState
import kotlinx.coroutines.launch

private val FaceKind.label: Int
    get() = when (this) {
        FaceKind.EYES -> R.string.fold_face_eyes
        FaceKind.VISOR -> R.string.fold_face_visor
        FaceKind.ROBOT -> R.string.fold_face_robot
        FaceKind.CAT -> R.string.fold_face_cat
        FaceKind.CHARACTER -> R.string.fold_face_character
        FaceKind.PICTURE -> R.string.fold_face_picture
    }

private val FaceColor.label: Int
    get() = when (this) {
        FaceColor.NEON -> R.string.fold_face_neon
        FaceColor.THEME -> R.string.fold_face_theme
        FaceColor.ICE -> R.string.fold_face_ice
        FaceColor.TERMINAL -> R.string.fold_face_terminal
    }

/** With an empty [text], the character gets back the name from its file. */
internal fun FoldSettings.renamed(id: Long, text: String, fromFile: String): FoldSettings {
    val name = characterName(text)
    return copy(characterNames = if (name.isEmpty() || name == fromFile) characterNames - id else characterNames + (id to name))
}

/** The previews move as if they were speaking, so one sees what one gets. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FacePicker(settings: FoldSettings, change: ((FoldSettings) -> FoldSettings) -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    var changes by remember { mutableIntStateOf(0) }
    val characters by produceState(emptyList<Pair<Long, FaceCharacter>>(), changes) { value = CharacterFile.all(context) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            if (saveFacePicture(context, uri)) change { it.copy(faceKey = FaceKind.PICTURE.key, facePicture = System.currentTimeMillis()) }
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val id = CharacterFile.save(context, uri)
            failed = id == null
            if (id != null) change { it.copy(faceKey = FaceKind.CHARACTER.key, faceCharacter = id) }
            changes++
        }
    }
    CompositionLocalProvider(LocalFoldSettings provides settings) {
        Column(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(12.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                (FaceKind.entries - FaceKind.PICTURE - FaceKind.CHARACTER).forEach { kind ->
                    FaceTile(kind == settings.face, stringResource(kind.label), { change { it.copy(faceKey = kind.key) } }) { TileFace(kind, settings.faceColor) }
                }
                val pictured = settings.facePicture != 0L
                FaceTile(settings.face == FaceKind.PICTURE, stringResource(FaceKind.PICTURE.label), {
                    // Tapping the own picture again changes it.
                    if (settings.face == FaceKind.PICTURE || !pictured) pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    else change { it.copy(faceKey = FaceKind.PICTURE.key) }
                }) {
                    if (pictured) TileFace(FaceKind.PICTURE, settings.faceColor)
                    else Icon(Icons.Rounded.AddPhotoAlternate, null, Modifier.height(52.dp), tint = MaterialTheme.colorScheme.primary)
                }
                characters.forEach { (id, character) ->
                    FaceTile(settings.face == FaceKind.CHARACTER && settings.faceCharacter == id, settings.characterNames[id] ?: character.name, {
                        change { it.copy(faceKey = FaceKind.CHARACTER.key, faceCharacter = id) }
                    }) { TileFace(FaceKind.CHARACTER, settings.faceColor, character) }
                }
                FaceTile(null, stringResource(FaceKind.CHARACTER.label), { failed = false; open.launch(arrayOf("*/*")) }) {
                    Icon(Icons.Rounded.FileOpen, null, Modifier.height(52.dp), tint = MaterialTheme.colorScheme.primary)
                }
            }
            if (failed) Text(stringResource(R.string.fold_face_character_failed), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            characters.firstOrNull { settings.face == FaceKind.CHARACTER && it.first == settings.faceCharacter }?.let { (id, character) ->
                CharacterActions(settings.characterNames[id] ?: character.name, rename = { text -> change { it.renamed(id, text, character.name) } }, delete = {
                    scope.launch {
                        change { if (it.faceCharacter != id) it else it.copy(faceKey = FaceKind.EYES.key, faceCharacter = 0) }
                        change { it.copy(characterNames = it.characterNames - id) }
                        CharacterFile.delete(context, id)
                        changes++
                    }
                })
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FaceColor.entries.forEach { color ->
                    FilterChip(color == settings.faceColor, { change { it.copy(faceColorKey = color.key) } }, { Text(stringResource(color.label)) })
                }
            }
        }
    }
}

private val speaking = VoiceChatUiState(VoiceChatPhase.AI_SPEAKING, spectrumBars = listOf(0.3f, 0.7f, 1f, 0.6f, 0.9f, 0.5f, 0.2f))

@Composable
private fun TileFace(kind: FaceKind, color: FaceColor, character: FaceCharacter? = null) =
    NoirFace(speaking, Modifier.fillMaxWidth().height(52.dp), kind, color, character = character)

/** [chosen] is null for a tile that only opens something. */
@Composable
private fun FaceTile(chosen: Boolean?, label: String, onClick: () -> Unit, face: @Composable () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier.width(76.dp).clip(shape).background(MaterialTheme.colorScheme.background)
            .border(if (chosen == true) 2.dp else 1.dp, MaterialTheme.colorScheme.run { if (chosen == true) primary else outlineVariant }, shape)
            .then(if (chosen == null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier.selectable(chosen, role = Role.RadioButton, onClick = onClick))
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        face()
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** What can be done with the character that is chosen. */
@Composable
private fun CharacterActions(name: String, rename: (String) -> Unit, delete: () -> Unit) {
    var renames by remember { mutableStateOf(false) }
    var deletes by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        IconButton({ renames = true }) { Icon(Icons.Rounded.Edit, stringResource(R.string.rename)) }
        IconButton({ deletes = true }) { Icon(Icons.Rounded.Delete, stringResource(R.string.delete)) }
    }
    if (renames) {
        var text by remember { mutableStateOf(name) }
        Question(stringResource(R.string.rename), stringResource(R.string.save), { rename(text) }, { renames = false }) {
            OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(16.dp))
        }
    }
    if (deletes) Question(name, stringResource(R.string.delete), delete, { deletes = false }) { Text(stringResource(R.string.fold_face_character_delete)) }
}

@Composable
private fun Question(title: String, yes: String, onYes: () -> Unit, close: () -> Unit, content: @Composable () -> Unit) = AlertDialog(
    onDismissRequest = close,
    containerColor = MaterialTheme.colorScheme.surfaceContainer,
    title = { Text(title) },
    text = content,
    confirmButton = { TextButton({ close(); onYes() }) { Text(yes) } },
    dismissButton = { TextButton(close) { Text(stringResource(R.string.cancel)) } },
)
