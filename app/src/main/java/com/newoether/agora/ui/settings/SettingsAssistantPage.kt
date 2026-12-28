package com.newoether.agora.ui.settings

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material.icons.rounded.Assistant
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.QuestionAnswer
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.Sms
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.newoether.agora.ears.Ears
import com.newoether.agora.speech.LocalSpeechModelStore
import com.newoether.agora.NoirApplication
import com.newoether.agora.R
import com.newoether.agora.assistant.AssistantOption
import com.newoether.agora.assistant.AssistantPreferences
import com.newoether.agora.assistant.DeviceReplies
import com.newoether.agora.assistant.NoirAssistantService
import com.newoether.agora.assistant.NoirNotificationService
import com.newoether.agora.data.modelDisplayName
import com.newoether.agora.data.repository.SettingsRepository
import com.newoether.agora.ui.icons.NoirMicFilledIcon
import com.newoether.agora.phone.PhoneUseIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Choosing NOIR as the phone's assistant, its permissions, and how it behaves. */
@Composable
internal fun SettingsAssistantPage(
    preferences: AssistantPreferences,
    settings: SettingsRepository,
    /** Listening for the name and the store of its model, or null where there is none. */
    ears: (() -> Pair<Ears, LocalSpeechModelStore>)? = null,
    onBack: () -> Unit,
) {
    var listening by rememberSaveable { mutableStateOf(false) }
    if (listening && ears != null) {
        BackHandler { listening = false }
        ears().let { (all, models) -> SettingsEarsPage(all, models) { listening = false } }
        return
    }
    var phoneUse by rememberSaveable { mutableStateOf(false) }
    if (phoneUse) {
        BackHandler { phoneUse = false }
        SettingsPhoneUsePage(settings) { phoneUse = false }
        return
    }
    val context = LocalContext.current
    // Android's own pages change these, so they are read again on return.
    var visit by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        visit++
        onPauseOrDispose { }
    }
    val replies = remember(visit) { NoirNotificationService.isAllowed(context) }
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
                            NoirMicFilledIcon, R.string.voice_audio_input, R.string.assistant_microphone_desc,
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
                    if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) {
                        add {
                            PermissionStep(
                                Icons.Rounded.Call, R.string.assistant_calls, R.string.assistant_calls_desc,
                                Manifest.permission.CALL_PHONE, visit,
                            ) { visit++ }
                        }
                        add {
                            PermissionStep(
                                Icons.Rounded.Sms, R.string.assistant_sms, R.string.assistant_sms_desc,
                                Manifest.permission.SEND_SMS, visit,
                            ) { visit++ }
                        }
                    }
                    add {
                        PermissionStep(
                            Icons.Rounded.CalendarMonth, R.string.assistant_calendar, R.string.assistant_calendar_desc,
                            listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR), visit,
                        ) { visit++ }
                    }
                    add {
                        SetupStep(
                            Icons.AutoMirrored.Rounded.Reply, R.string.assistant_replies, R.string.assistant_replies_desc,
                            R.string.assistant_allow, replies,
                        ) { openNotificationAccess(context) }
                    }
                    add {
                        PhoneUseStep(settings, visit) { phoneUse = true }
                    }
                },
            )
            if (ears != null) SettingsGroup(title = stringResource(R.string.ears_title), items = listOf({
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.ears_title)) }, supportingContent = { Text(stringResource(R.string.ears_title_desc, ears().first.name)) },
                    leadingContent = { Icon(Icons.Rounded.Hearing, null, tint = MaterialTheme.colorScheme.primary) }, modifier = Modifier.clickable { listening = true },
                )
            }))
            val chosen by preferences.settings.collectAsState()
            if (replies) ReplyApps(chosen.replyApps, visit, preferences::setReplyApp)
            SettingsGroup(
                title = stringResource(R.string.assistant_behavior),
                items = buildList {
                    add { AssistantModel(chosen.model, preferences::setModel, settings) }
                    AssistantOption.entries.forEach { option ->
                        add { OptionSwitch(option, option in chosen) { preferences.set(option, it) } }
                        if (option == AssistantOption.ASK) add { ControlSwitch(settings) }
                    }
                },
            )
        }
        Text(
            stringResource(R.string.assistant_note) + "\n\n" + stringResource(R.string.assistant_restricted),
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
) = PermissionStep(icon, title, description, listOf(permission), visit, onAnswer)

@Composable
private fun PermissionStep(
    icon: ImageVector,
    @StringRes title: Int,
    @StringRes description: Int,
    permissions: List<String>,
    visit: Int,
    onAnswer: () -> Unit,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        val refused = answers.filterValues { !it }.keys
        // Android no longer asks after two refusals; only its own page can still change the answer.
        if (activity != null && refused.isNotEmpty() && refused.none(activity::shouldShowRequestPermissionRationale)) openAppInfo(activity)
        onAnswer()
    }
    val granted = remember(visit) {
        permissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    }
    SetupStep(icon, title, description, R.string.assistant_allow, granted) { ask.launch(permissions.toTypedArray()) }
}

@Composable
private fun PhoneUseStep(settings: SettingsRepository, visit: Int, onOpen: () -> Unit) {
    val context = LocalContext.current
    val config by settings.phoneUse.collectAsState()
    val ready by produceState(false, config, visit) {
        value = config.enabled && (context.applicationContext as? NoirApplication)?.awaitContainer()?.phoneUse?.readiness(config.mode) == true
    }
    SetupStep(PhoneUseIcon, R.string.phone_title, R.string.assistant_phone_use_desc, R.string.assistant_setup_group, ready, onOpen)
}

/** The same switch as in Phone Use, the other way round. */
@Composable
private fun ControlSwitch(settings: SettingsRepository) {
    val config by settings.phoneUse.collectAsState()
    val scope = rememberCoroutineScope()
    val change = { on: Boolean -> scope.launch { settings.phoneUseStore.setConfirmClaim(!on) }; Unit }
    SettingsItem(
        headlineContent = { Text(stringResource(R.string.assistant_control)) },
        supportingContent = { Text(stringResource(R.string.assistant_control_desc)) },
        leadingContent = { Icon(PhoneUseIcon, null, tint = MaterialTheme.colorScheme.primary) },
        trailingContent = { Switch(checked = !config.confirmClaim, onCheckedChange = change) },
        modifier = Modifier.clickable { change(config.confirmClaim) },
    )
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
        AssistantOption.ASK ->
            Triple(Icons.Rounded.QuestionAnswer, R.string.assistant_ask, R.string.assistant_ask_desc)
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

/** Which apps the notification access is used for. None until the user chooses. */
@Composable
private fun ReplyApps(chosen: Set<String>, visit: Int, onChange: (String, Boolean) -> Unit) {
    val context = LocalContext.current
    val apps by produceState(emptyList<Pair<String, String>>(), visit) {
        value = withContext(Dispatchers.IO) { DeviceReplies.candidates(context, chosen) }
    }
    if (apps.isEmpty()) return
    SettingsGroup(
        title = stringResource(R.string.assistant_replies_apps),
        items = apps.map { (name, label) ->
            {
                SettingsItem(
                    headlineContent = { Text(label) },
                    trailingContent = { Switch(checked = name in chosen, onCheckedChange = { onChange(name, it) }) },
                    modifier = Modifier.clickable { onChange(name, name !in chosen) },
                )
            }
        },
    )
}

private fun openNotificationAccess(context: Context) {
    val own = Intent("android.settings.NOTIFICATION_LISTENER_DETAIL_SETTINGS").putExtra(
        "android.provider.extra.NOTIFICATION_LISTENER_COMPONENT_NAME",
        ComponentName(context, NoirNotificationService::class.java).flattenToString(),
    )
    for (page in listOf(own, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))) {
        try {
            context.startActivity(page)
            return
        } catch (_: ActivityNotFoundException) {
            // Older phones only have the list.
        }
    }
}

private fun openAppInfo(activity: Activity) = activity.startActivity(
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null)),
)
