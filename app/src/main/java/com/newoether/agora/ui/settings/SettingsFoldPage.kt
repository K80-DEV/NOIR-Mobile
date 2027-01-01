package com.newoether.agora.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.data.FoldFeature
import com.newoether.agora.data.FoldFeature.*
import com.newoether.agora.data.FoldSettings
import com.newoether.agora.data.FoldSettingsStore
import com.newoether.agora.ui.fold.ChatFace
import com.newoether.agora.ui.fold.ChatMood
import com.newoether.agora.ui.fold.Feeling
import com.newoether.agora.ui.fold.LocalFoldSettings
import com.newoether.agora.widget.setWidgetsOffered
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** Title and description. */
internal val FoldFeature.text: Pair<Int, Int>
    get() = when (this) {
        LIST -> R.string.fold_list to R.string.fold_list_desc
        SETTINGS -> R.string.fold_settings to R.string.fold_settings_desc
        TASKS -> R.string.fold_tasks to R.string.fold_tasks_desc
        PANEL -> R.string.fold_panel to R.string.fold_panel_desc
        PHONE_SCREEN -> R.string.fold_screen to R.string.fold_screen_desc
        SECOND_CHAT -> R.string.fold_second to R.string.fold_second_desc
        ASK_BOTH -> R.string.fold_both to R.string.fold_both_desc
        SWAP -> R.string.fold_swap to R.string.fold_swap_desc
        HINGE -> R.string.fold_hinge to R.string.fold_hinge_desc
        FOLLOW -> R.string.fold_follow to R.string.fold_follow_desc
        DROP -> R.string.fold_drop to R.string.fold_drop_desc
        DRAG -> R.string.fold_drag to R.string.fold_drag_desc
        PHONE -> R.string.fold_phone to R.string.fold_phone_desc
        DESK -> R.string.fold_desk to R.string.fold_desk_desc
        DESK_TEXT -> R.string.fold_desk_text to R.string.fold_desk_text_desc
        DESK_AWAKE -> R.string.fold_desk_awake to R.string.fold_desk_awake_desc
        DESK_VOICE -> R.string.fold_desk_voice to R.string.fold_desk_voice_desc
        FACE -> R.string.fold_face_voice to R.string.fold_face_desc
        TEXT_FACE -> R.string.fold_text_face to R.string.fold_text_face_desc
        FEELINGS -> R.string.fold_feelings to R.string.fold_feelings_desc
        FLASH -> R.string.fold_flash to R.string.fold_flash_desc
        NUDGE -> R.string.fold_nudge to R.string.fold_nudge_desc
        CLOSE_VOICE -> R.string.fold_close_voice to R.string.fold_close_voice_desc
        CLOSE_LOCK -> R.string.fold_close_lock to R.string.fold_close_lock_desc
        OTHER_SIDE -> R.string.panel_other_side to R.string.panel_other_side_desc
        FACE_TAB -> R.string.panel_face_tab to R.string.panel_face_tab_desc
        COVER -> R.string.fold_cover to R.string.fold_cover_desc
        COVER_TALL -> R.string.fold_cover_tall to R.string.fold_cover_tall_desc
        COVER_PRIVATE -> R.string.fold_cover_private to R.string.fold_cover_private_desc
        WIDGET -> R.string.fold_widget to R.string.fold_widget_desc
        WINDOW -> R.string.fold_window to R.string.fold_window_desc
        KEYS -> R.string.fold_keys to R.string.fold_keys_desc
    }

private val FoldFeature.icon: ImageVector
    get() = when (this) {
        LIST -> Icons.Rounded.ViewSidebar
        SETTINGS -> Icons.Rounded.Settings
        TASKS -> Icons.Rounded.Repeat
        PANEL -> Icons.Rounded.VerticalSplit
        PHONE_SCREEN -> Icons.Rounded.Devices
        SECOND_CHAT -> Icons.Rounded.Forum
        ASK_BOTH -> Icons.Rounded.CallSplit
        SWAP -> Icons.Rounded.SwapHoriz
        HINGE -> Icons.Rounded.AutoStories
        FOLLOW -> Icons.Rounded.Visibility
        DROP -> Icons.Rounded.MoveToInbox
        DRAG -> Icons.Rounded.DragIndicator
        PHONE -> Icons.Rounded.Smartphone
        DESK -> Icons.Rounded.LaptopChromebook
        DESK_TEXT -> Icons.Rounded.TextFields
        DESK_AWAKE -> Icons.Rounded.LightMode
        DESK_VOICE -> Icons.Rounded.Mic
        FACE -> Icons.Rounded.RecordVoiceOver
        TEXT_FACE -> Icons.Rounded.Face
        FEELINGS -> Icons.Rounded.Mood
        OTHER_SIDE -> Icons.Rounded.SwapHoriz
        FACE_TAB -> Icons.Rounded.Portrait
        FLASH -> Icons.Rounded.AutoAwesome
        NUDGE -> Icons.Rounded.TouchApp
        CLOSE_VOICE -> Icons.Rounded.MicOff
        CLOSE_LOCK -> Icons.Rounded.Lock
        COVER, COVER_TALL -> Icons.Rounded.Smartphone
        COVER_PRIVATE -> Icons.Rounded.VisibilityOff
        WIDGET -> Icons.Rounded.Widgets
        WINDOW -> Icons.Rounded.OpenInNew
        KEYS -> Icons.Rounded.Keyboard
    }

/** Every feature is in exactly one group. */
internal val foldGroups: List<Pair<Int, List<FoldFeature>>> = listOf(
    R.string.fold_group_wide to listOf(LIST, SETTINGS, TASKS, PANEL, PHONE_SCREEN, SECOND_CHAT, ASK_BOTH, SWAP),
    R.string.fold_group_split to listOf(WINDOW, FOLLOW, DROP, DRAG, PHONE, KEYS),
    R.string.fold_group_half to listOf(HINGE, DESK, DESK_TEXT, DESK_AWAKE, DESK_VOICE),
    R.string.fold_group_moves to listOf(FLASH, NUDGE, CLOSE_VOICE, CLOSE_LOCK),
    R.string.fold_group_cover to listOf(COVER, COVER_TALL, COVER_PRIVATE, WIDGET),
)

/** These are about every phone and have a page of their own. */
internal val faceFeatures = listOf(TEXT_FACE, FACE_TAB, FACE, FEELINGS)

/** This one is with the width of the list. */
internal val looksFeatures = listOf(OTHER_SIDE)

/** Those that do nothing while another one is off. */
internal fun FoldFeature.needs(): FoldFeature? = when (this) {
    ASK_BOTH -> SECOND_CHAT
    DRAG -> PANEL
    DESK_TEXT, DESK_AWAKE, DESK_VOICE -> DESK
    else -> null
}

@Composable
internal fun SettingsFoldPage(store: FoldSettingsStore, onBack: () -> Unit) {
    val settings by store.settings.collectAsState(null)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val shown = settings ?: return
    CollapsingSettingsScaffold(title = stringResource(R.string.fold_title), onBack = onBack, scrollState = rememberSettingsScrollState()) {
        SettingsGroupColumn {
            foldGroups.forEach { (title, features) ->
                SettingsGroup(title = stringResource(title), items = buildList {
                    if (HINGE in features) add {
                        BendRow(shown.bend) { bend -> scope.launch { store.change { it.copy(bend = bend) } } }
                    }
                    features.forEach { feature ->
                        add {
                            FoldSwitch(feature, shown.on(feature), enabled = feature.needs()?.let(shown::on) != false) { on ->
                                if (feature == WIDGET) setWidgetsOffered(context, on)
                                scope.launch { store.change { it.with(feature, on) } }
                            }
                        }
                    }
                })
            }
        }
    }
}

/** How the AI looks, and where. */
@Composable
internal fun SettingsFacePage(store: FoldSettingsStore, onBack: () -> Unit) {
    val settings by store.settings.collectAsState(null)
    val scope = rememberCoroutineScope()
    val shown = settings ?: return
    CollapsingSettingsScaffold(title = stringResource(R.string.fold_face), onBack = onBack, scrollState = rememberSettingsScrollState()) {
        SettingsGroupColumn {
            SettingsGroup(title = "", items = buildList {
                add {
                    FacePicker(shown) { change -> scope.launch { store.change(change) } }
                }
                faceFeatures.forEach { feature ->
                    add { FoldSwitch(feature, shown.on(feature), enabled = true) { on -> scope.launch { store.change { it.with(feature, on) } } } }
                    if (feature == TEXT_FACE && shown.on(feature)) add {
                        FaceSizeRow(shown) { size -> scope.launch { store.change { it.copy(textFaceSize = size) } } }
                    }
                }
            })
        }
    }
}

@Composable
internal fun FoldSwitch(feature: FoldFeature, on: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    val (title, description) = feature.text
    SettingsItem(
        headlineContent = { Text(stringResource(title)) },
        supportingContent = { Text(stringResource(description)) },
        leadingContent = { Icon(feature.icon, null, tint = MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) 1f else 0.4f)) },
        trailingContent = { Switch(checked = on, onCheckedChange = null, enabled = enabled) },
        modifier = Modifier.toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = change),
    )
}

/** The face below the slider is as big as in the chat. It is below, so that the slider stays under the finger. */
@Composable
internal fun FaceSizeRow(settings: FoldSettings, save: (Int) -> Unit) {
    var moved by remember(settings.textFaceSize) { mutableFloatStateOf(settings.textFaceSize.toFloat()) }
    val now = moved.roundToInt()
    val title = stringResource(R.string.fold_face_size)
    SettingsItem(
        headlineContent = { Text(title) },
        supportingContent = {
            Column {
                Slider(
                    value = moved, onValueChange = { moved = (it / 4).roundToInt() * 4f }, onValueChangeFinished = { save(moved.roundToInt()) },
                    valueRange = FoldSettings.TEXT_FACES.first.toFloat()..FoldSettings.TEXT_FACES.last.toFloat(), steps = 17,
                    modifier = Modifier.semantics { contentDescription = title },
                )
                CompositionLocalProvider(LocalFoldSettings provides settings) { ChatFace(ChatMood.WRITES, Feeling.CALM, now.dp) }
            }
        },
        leadingContent = { Icon(Icons.Rounded.PhotoSizeSelectLarge, null, tint = MaterialTheme.colorScheme.primary) },
    )
}

/** When the layout follows the hinge: from a tenth closed to a right angle. */
@Composable
private fun BendRow(bend: Int, save: (Int) -> Unit) {
    var moved by remember(bend) { mutableFloatStateOf(bend.toFloat()) }
    val now = moved.roundToInt()
    SettingsItem(
        headlineContent = { Text(stringResource(R.string.fold_bend)) },
        supportingContent = {
            Column {
                Text(stringResource(R.string.fold_bend_desc, now, 180 - now * 180 / 100))
                Slider(
                    value = moved, onValueChange = { moved = (it / 5).roundToInt() * 5f }, onValueChangeFinished = { save(moved.roundToInt()) },
                    valueRange = FoldSettings.BENDS.first.toFloat()..FoldSettings.BENDS.last.toFloat(), steps = 7,
                )
            }
        },
        leadingContent = { Icon(Icons.Rounded.AutoStories, null, tint = MaterialTheme.colorScheme.primary) },
    )
}
