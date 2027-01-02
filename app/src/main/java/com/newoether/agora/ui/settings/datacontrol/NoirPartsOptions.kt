package com.newoether.agora.ui.settings.datacontrol

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SettingsSuggest
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import com.newoether.agora.R
import com.newoether.agora.sync.noir.NoirSyncPart
import com.newoether.agora.sync.noir.NoirSyncParts
import com.newoether.agora.ui.settings.SettingsGroup

/** A switch for everything that syncs. The same list is on the website. */
@Composable
internal fun NoirPartsOptions(parts: NoirSyncParts) {
    val off by parts.off.collectAsState()
    SettingsGroup(title = stringResource(R.string.noir_parts), items = NoirSyncPart.entries.map<NoirSyncPart, @Composable () -> Unit> { part ->
        {
            val (icon, title) = when (part) {
                NoirSyncPart.CHATS -> Icons.AutoMirrored.Rounded.Chat to R.string.kind_chats
                NoirSyncPart.MEMORIES -> Icons.Rounded.Psychology to R.string.export_category_memories
                NoirSyncPart.PROMPTS -> Icons.Rounded.TextFields to R.string.settings_prompts
                NoirSyncPart.SKILLS -> Icons.Rounded.AutoStories to R.string.skills_title
                NoirSyncPart.SETTINGS -> Icons.Rounded.Settings to R.string.settings_title
                NoirSyncPart.PROFILE -> Icons.Rounded.Groups to R.string.profile_title
                NoirSyncPart.TASKS -> Icons.Rounded.Event to R.string.tasks
                NoirSyncPart.FACE -> Icons.Rounded.Face to R.string.fold_face
                NoirSyncPart.HARNESS -> Icons.Rounded.SettingsSuggest to R.string.harness_group
                NoirSyncPart.DEVELOPER -> Icons.Rounded.BugReport to R.string.settings_developer
            }
            NoirSwitch(icon, title, null, part.key !in off) { parts.turn(part, it) }
        }
    })
    NoirNote(stringResource(R.string.noir_parts_info))
}
