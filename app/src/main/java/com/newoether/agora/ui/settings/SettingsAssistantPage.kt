package com.newoether.agora.ui.settings

import android.Manifest
import com.newoether.agora.assistant.ChatKinds
import com.newoether.agora.helper.HelperService
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.AutoDelete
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
import androidx.compose.material.icons.rounded.Tune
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

/** The pages of the assistant. Each is short, so that nothing has to be looked for in one long list. */
private enum class AssistantPage(@StringRes val title: Int, @StringRes val description: Int, val icon: ImageVector) {
    SETUP(R.string.assistant_setup_group, R.string.assistant_setup_desc, Icons.Rounded.CheckCircle),
    LISTENING(R.string.ears_title, R.string.ears_title_desc, Icons.Rounded.Hearing),
    BEHAVIOR(R.string.assistant_behavior, R.string.assistant_behavior_desc, Icons.Rounded.Tune),
    PROMPT(R.string.assistant_prompt, R.string.assistant_prompt_desc, Icons.Rounded.Psychology),
    HELPER(R.string.helper_title, R.string.helper_desc, Icons.Rounded.CalendarMonth),
    MESSAGES(R.string.assistant_messages, R.string.assistant_messages_desc, Icons.AutoMirrored.Rounded.Reply),
    PHONE(R.string.phone_title, R.string.assistant_phone_use_desc, PhoneUseIcon),
}

/** Choosing NOIR as the phone's assistant, its permissions, and how it behaves. */
@Composable
internal fun SettingsAssistantPage(
    preferences: AssistantPreferences,
    settings: SettingsRepository,
    /** Listening for the name and the store of its model, or null where there is none. */
    ears: (() -> Pair<Ears, LocalSpeechModelStore>)? = null,
    kinds: ChatKinds? = null,
    ask: (suspend (String, String) -> String)? = null,
    helper: HelperService? = null,
    onBack: () -> Unit,
) {
    var open by rememberSaveable { mutableStateOf<AssistantPage?>(null) }
    // Android's own pages change these, so they are read again on return.
    var visit by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        visit++
        onPauseOrDispose { }
    }
    val back = { open = null }
    BackHandler(open != null, back)
    when (open) {
        AssistantPage.HELPER -> LocalContext.current.let { context -> helper?.let { SettingsHelperPage(it, settings, visit, { openNotificationAccess(context) }, back) } }
        null -> AssistantHome(settings, ears, ask != null, visit, onBack) { open = it }
        AssistantPage.SETUP -> AssistantScaffold(R.string.assistant_setup_group, settings, back) {
            SetupSteps(visit) { visit++ }
            Note(stringResource(R.string.assistant_restricted))
        }
        AssistantPage.BEHAVIOR -> AssistantScaffold(R.string.assistant_behavior, settings, back) { Behavior(preferences, settings, kinds) }
        AssistantPage.PROMPT -> AssistantPromptPage(preferences, settings, ask ?: { _, _ -> "" }, back)
        AssistantPage.MESSAGES -> AssistantScaffold(R.string.assistant_messages, settings, back) { Messages(preferences, visit) }
        AssistantPage.LISTENING -> ears?.invoke()?.let { (all, models) -> SettingsEarsPage(all, models, back) }
        AssistantPage.PHONE -> SettingsPhoneUsePage(settings, back)
    }
}

@Composable
private fun AssistantScaffold(@StringRes title: Int, settings: SettingsRepository, onBack: () -> Unit, content: @Composable () -> Unit) {
    val showDocFab by settings.showDocumentationFab.collectAsState()
    CollapsingSettingsScaffold(
        title = stringResource(title), onBack = onBack,
        floatingActionButton = { if (showDocFab) DocumentationFab("assistant.md") },
    ) {
        SettingsGroupColumn { content() }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Note(text: String) = Text(
    text, Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
private fun AssistantHome(
    settings: SettingsRepository, ears: (() -> Pair<Ears, LocalSpeechModelStore>)?, prompt: Boolean, visit: Int, onBack: () -> Unit, onOpen: (AssistantPage) -> Unit,
) = AssistantScaffold(R.string.assistant_title, settings, onBack) {
    // Without this nothing else here does anything, so it stays in sight until it is done.
    val context = LocalContext.current
    if (!remember(visit) { NoirAssistantService.isChosen(context) }) SettingsGroup(items = listOf({ RoleStep(visit) }))
    SettingsGroup(items = AssistantPage.entries.filter { (it != AssistantPage.LISTENING || ears != null) && (it !in setOf(AssistantPage.PROMPT, AssistantPage.HELPER) || prompt) }.map { page ->
        {
            val name = if (page == AssistantPage.LISTENING) ears?.invoke()?.first?.name.orEmpty() else ""
            SettingsItem(
                headlineContent = { Text(stringResource(page.title)) }, supportingContent = { Text(stringResource(page.description, name)) },
                leadingContent = { Icon(page.icon, null, tint = MaterialTheme.colorScheme.primary) }, modifier = Modifier.clickable { onOpen(page) },
            )
        }
    })
    Note(stringResource(R.string.assistant_note))
}

@Composable
private fun RoleStep(visit: Int) {
    val context = LocalContext.current
    val chosen = remember(visit) { NoirAssistantService.isChosen(context) }
    SetupStep(
        Icons.Rounded.Assistant, R.string.assistant_role, if (chosen) R.string.assistant_role_on else R.string.assistant_role_off,
        R.string.assistant_choose, chosen,
    ) { openAssistantChoice(context) }
}

@Composable
private fun SetupSteps(visit: Int, onAnswer: () -> Unit) {
    val context = LocalContext.current
    SettingsGroup(items = buildList {
        add { RoleStep(visit) }
        add {
            PermissionStep(
                NoirMicFilledIcon, R.string.voice_audio_input, R.string.assistant_microphone_desc,
                Manifest.permission.RECORD_AUDIO, visit,
            ) { onAnswer() }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add {
            PermissionStep(
                Icons.Rounded.Notifications, R.string.phone_notifications_permission,
                R.string.assistant_notifications_desc, Manifest.permission.POST_NOTIFICATIONS, visit,
            ) { onAnswer() }
        }
        add {
            PermissionStep(
                Icons.Rounded.Contacts, R.string.assistant_contacts, R.string.assistant_contacts_desc,
                Manifest.permission.READ_CONTACTS, visit,
            ) { onAnswer() }
        }
        if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) {
            add {
                PermissionStep(
                    Icons.Rounded.Call, R.string.assistant_calls, R.string.assistant_calls_desc,
                    Manifest.permission.CALL_PHONE, visit,
                ) { onAnswer() }
            }
            add {
                PermissionStep(
                    Icons.Rounded.Sms, R.string.assistant_sms, R.string.assistant_sms_desc,
                    Manifest.permission.SEND_SMS, visit,
                ) { onAnswer() }
            }
        }
        add {
            PermissionStep(
                Icons.Rounded.CalendarMonth, R.string.assistant_calendar, R.string.assistant_calendar_desc,
                listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR), visit,
            ) { onAnswer() }
        }
    })
}

@Composable
private fun Behavior(preferences: AssistantPreferences, settings: SettingsRepository, kinds: ChatKinds?) {
    val chosen by preferences.settings.collectAsState()
    val switches = @Composable { option: AssistantOption -> OptionSwitch(option, option in chosen) { preferences.set(option, it) } }
    SettingsGroup(title = stringResource(R.string.assistant_talking), items = listOf<@Composable () -> Unit>(
        { AssistantModel(chosen.model, preferences::setModel, settings) },
        { switches(AssistantOption.LISTEN) }, { switches(AssistantOption.KEEP) }, { switches(AssistantOption.BACKGROUND) },
    ))
    SettingsGroup(title = stringResource(R.string.assistant_allowed), items = listOf<@Composable () -> Unit>(
        { switches(AssistantOption.SCREEN) }, { switches(AssistantOption.ACTIONS) }, { switches(AssistantOption.ASK) },
        { ControlSwitch(settings) }, { switches(AssistantOption.LOCKED) },
    ))
    if (kinds != null) SettingsGroup(items = listOf({ KeepChats(kinds) }))
}

@Composable
private fun Messages(preferences: AssistantPreferences, visit: Int) {
    val context = LocalContext.current
    val chosen by preferences.settings.collectAsState()
    val allowed = remember(visit) { NoirNotificationService.isAllowed(context) }
    SettingsGroup(items = listOf({
        SetupStep(Icons.AutoMirrored.Rounded.Reply, R.string.assistant_replies, R.string.assistant_replies_desc, R.string.assistant_allow, allowed) { openNotificationAccess(context) }
    }))
    if (allowed) ReplyApps(chosen.replyApps, visit, preferences::setReplyApp)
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

/** Quick questions pile up. Off by default, and what the user wants to keep stays. */
@Composable
private fun KeepChats(kinds: ChatKinds) {
    val keep by kinds.keep.collectAsState()
    val options = listOf(0, 7, 30, 90, 365).map { "$it" to if (it == 0) stringResource(R.string.kind_keep_never) else pluralStringResource(R.plurals.kind_keep_days, it, it) }
    SpeechDropdownItem(
        title = stringResource(R.string.kind_keep), description = stringResource(R.string.kind_keep_desc), icon = Icons.Rounded.AutoDelete,
        selectedLabel = options.firstOrNull { it.first == "${keep.days}" }?.second ?: pluralStringResource(R.plurals.kind_keep_days, keep.days, keep.days),
        options = options, selectedKey = "${keep.days}", onSelect = { kinds.setKeep(it.toInt()) },
    )
}

@Composable
internal fun AssistantModel(
    selected: String?, onSelect: (String?) -> Unit, settings: SettingsRepository,
    @StringRes title: Int = R.string.assistant_model, @StringRes description: Int = R.string.assistant_model_desc,
) {
    val enabled by settings.enabledModels.collectAsState()
    val aliases by settings.modelAliases.collectAsState()
    val providers by settings.customProviders.collectAsState()
    val same = stringResource(R.string.assistant_model_same)
    val options = listOf("" to same) + enabled
        .map { it to modelDisplayName(it, aliases, providers, showProviderName = true) }
        .sortedBy { it.second.lowercase() }
    SpeechDropdownItem(
        title = stringResource(title),
        description = stringResource(description),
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
