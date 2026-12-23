package com.newoether.agora.ui.settings

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Assistant
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.newoether.agora.R
import com.newoether.agora.assistant.AssistantOption
import com.newoether.agora.assistant.AssistantPreferences
import com.newoether.agora.assistant.NoirAssistantService
import com.newoether.agora.data.modelDisplayName
import com.newoether.agora.data.repository.SettingsRepository
import com.newoether.agora.ui.icons.AgoraMicFilledIcon

/** Choosing NOIR as the phone's assistant, its permissions, and how it behaves. */
@Composable
internal fun SettingsAssistantPage(
    preferences: AssistantPreferences,
    settings: SettingsRepository,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    // Android's own pages change these, so they are read again on return.
    var visit by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        visit++
        onPauseOrDispose { }
    }
    val showDocFab by settings.showDocumentationFab.collectAsState()
    CollapsingSettingsScaffold(
        title = stringResource(R.string.assistant_title),
        onBack = onBack,
        floatingActionButton = { if (showDocFab) DocumentationFab("assistant.md") },
    ) {
        SettingsGroupColumn {
            SettingsGroup(
                title = stringResource(R.string.assistant_setup_group),
                items = buildList {
                    add {
                        val chosen = remember(visit) { NoirAssistantService.isChosen(context) }
                        SetupStep(
                            Icons.Rounded.Assistant, R.string.assistant_role,
                            if (chosen) R.string.assistant_role_on else R.string.assistant_role_off,
                            R.string.assistant_choose, chosen,
                        ) { openAssistantChoice(context) }
                    }
                    add {
                        PermissionStep(
                            AgoraMicFilledIcon, R.string.voice_audio_input, R.string.assistant_microphone_desc,
                            Manifest.permission.RECORD_AUDIO, visit,
                        ) { visit++ }
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add {
                        PermissionStep(
                            Icons.Rounded.Notifications, R.string.phone_notifications_permission,
                            R.string.assistant_notifications_desc, Manifest.permission.POST_NOTIFICATIONS, visit,
                        ) { visit++ }
                    }
                    add {
                        PermissionStep(
                            Icons.Rounded.Contacts, R.string.assistant_contacts, R.string.assistant_contacts_desc,
                            Manifest.permission.READ_CONTACTS, visit,
                        ) { visit++ }
                    }
                },
            )
            val chosen by preferences.settings.collectAsState()
            SettingsGroup(
                title = stringResource(R.string.assistant_behavior),
                items = buildList {
                    add { AssistantModel(chosen.model, preferences::setModel, settings) }
                    AssistantOption.entries.forEach { option ->
                        add { OptionSwitch(option, option in chosen) { preferences.set(option, it) } }
                    }
                },
            )
        }
        Text(
            stringResource(R.string.assistant_note),
            Modifier.padding(16.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun SetupStep(
    icon: ImageVector,
    @StringRes title: Int,
    @StringRes description: Int,
    @StringRes action: Int,
    done: Boolean,
    onClick: () -> Unit,
) {
    SettingsItem(
        headlineContent = { Text(stringResource(title)) },
        supportingContent = { Text(stringResource(description)) },
        leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
        trailingContent = {
            if (done) {
                Icon(
                    Icons.Rounded.CheckCircle, stringResource(R.string.assistant_done),
                    tint = MaterialTheme.colorScheme.primary,
                )
            } else {
                TextButton(onClick = onClick) { Text(stringResource(action)) }
            }
        },
    )
}

@Composable
private fun PermissionStep(
    icon: ImageVector,
    @StringRes title: Int,
    @StringRes description: Int,
    permission: String,
    visit: Int,
    onAnswer: () -> Unit,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // Android no longer asks after two refusals; only its own page can still change the answer.
        if (!granted && activity?.shouldShowRequestPermissionRationale(permission) == false) openAppInfo(activity)
        onAnswer()
    }
    val granted = remember(visit) {
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }
    SetupStep(icon, title, description, R.string.assistant_allow, granted) { ask.launch(permission) }
}

@Composable
private fun OptionSwitch(option: AssistantOption, on: Boolean, onChange: (Boolean) -> Unit) {
    val (icon, title, description) = when (option) {
        AssistantOption.LISTEN ->
            Triple(Icons.Rounded.Hearing, R.string.assistant_listen, R.string.assistant_listen_desc)
        AssistantOption.SCREEN ->
            Triple(Icons.Rounded.Screenshot, R.string.assistant_screen, R.string.assistant_screen_desc)
        AssistantOption.ACTIONS ->
            Triple(Icons.Rounded.TouchApp, R.string.assistant_actions, R.string.assistant_actions_desc)
        AssistantOption.KEEP ->
            Triple(Icons.Rounded.History, R.string.assistant_keep, R.string.assistant_keep_desc)
        AssistantOption.BACKGROUND ->
            Triple(Icons.Rounded.RecordVoiceOver, R.string.assistant_background, R.string.assistant_background_desc)
        AssistantOption.LOCKED ->
            Triple(Icons.Rounded.Lock, R.string.assistant_locked, R.string.assistant_locked_desc)
    }
    SettingsItem(
        headlineContent = { Text(stringResource(title)) },
        supportingContent = { Text(stringResource(description)) },
        leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
        trailingContent = { Switch(checked = on, onCheckedChange = onChange) },
        modifier = Modifier.clickable { onChange(!on) },
    )
}

@Composable
private fun AssistantModel(selected: String?, onSelect: (String?) -> Unit, settings: SettingsRepository) {
    val enabled by settings.enabledModels.collectAsState()
    val aliases by settings.modelAliases.collectAsState()
    val providers by settings.customProviders.collectAsState()
    val same = stringResource(R.string.assistant_model_same)
    val options = listOf("" to same) + enabled
        .map { it to modelDisplayName(it, aliases, providers, showProviderName = true) }
        .sortedBy { it.second.lowercase() }
    SpeechDropdownItem(
        title = stringResource(R.string.assistant_model),
        description = stringResource(R.string.assistant_model_desc),
        icon = Icons.Rounded.Layers,
        selectedLabel = options.firstOrNull { it.first == selected.orEmpty() }?.second
            ?: stringResource(R.string.assistant_model_gone),
        options = options,
        selectedKey = selected.orEmpty(),
        onSelect = { onSelect(it.ifEmpty { null }) },
    )
}

private fun openAssistantChoice(context: Context) {
    for (page in listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) {
        try {
            context.startActivity(Intent(page))
            return
        } catch (_: ActivityNotFoundException) {
            // Some phones only have the second page.
        }
    }
}

private fun openAppInfo(activity: Activity) = activity.startActivity(
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null)),
)
