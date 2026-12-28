package com.newoether.agora.ui.settings

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.newoether.agora.R
import com.newoether.agora.ui.components.NoirDropdownMenu
import com.newoether.agora.ui.components.NoirDropdownMenuItem
import com.newoether.agora.update.AppUpdater
import com.newoether.agora.update.UpdateMethod
import com.newoether.agora.update.UpdatePreferences
import com.newoether.agora.update.UpdateSettings
import kotlinx.coroutines.launch

private val UpdateMethod.title: Int
    @StringRes get() = when (this) {
        UpdateMethod.SYSTEM -> R.string.noir_update_system
        UpdateMethod.SHIZUKU -> R.string.noir_update_shizuku
        UpdateMethod.ROOT -> R.string.noir_update_root
        UpdateMethod.BROWSER -> R.string.noir_update_browser
    }

private val UpdateMethod.about: Int
    @StringRes get() = when (this) {
        UpdateMethod.SYSTEM -> R.string.noir_update_system_desc
        UpdateMethod.SHIZUKU -> R.string.noir_update_shizuku_desc
        UpdateMethod.ROOT -> R.string.noir_update_root_desc
        UpdateMethod.BROWSER -> R.string.noir_update_browser_desc
    }

@Composable
internal fun SettingsUpdateSection(preferences: UpdatePreferences, updater: AppUpdater, onGuide: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by preferences.settings.collectAsState()
    var mayInstall by remember { mutableStateOf(true) }
    var shizuku by remember { mutableStateOf(true) }
    LifecycleResumeEffect(settings.method) {
        mayInstall = Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()
        shizuku = updater.shizukuReady()
        onPauseOrDispose { }
    }
    SettingsUpdateContent(
        settings, mayInstall, shizuku,
        onChange = { change ->
            scope.launch { preferences.change(change) }
        },
        onAllow = {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName)))
            }
        },
        onShizuku = { if (com.newoether.agora.phone.PrivilegeApp.available(context)) updater.askShizuku() else onGuide() },
    )
}

@Composable
internal fun SettingsUpdateContent(
    settings: UpdateSettings,
    mayInstall: Boolean,
    shizukuReady: Boolean,
    onChange: ((UpdateSettings) -> UpdateSettings) -> Unit,
    onAllow: () -> Unit,
    onShizuku: () -> Unit,
) {
    var warning by remember { mutableStateOf(false) }
    if (warning) SecurityUpdatesOffDialog(
        onKeep = { warning = false },
        onTurnOff = { warning = false; onChange { it.copy(security = false) } },
    )
    SettingsGroup(title = stringResource(R.string.noir_update_group), items = buildList {
        add {
            Toggle(
                Icons.Rounded.Security, R.string.noir_update_security,
                if (settings.security) R.string.noir_update_security_desc else R.string.noir_update_security_off_desc,
                settings.security, alarming = !settings.security,
            ) { on -> if (on) onChange { it.copy(security = true) } else warning = true }
        }
        add {
            Choice(
                Icons.Rounded.InstallMobile, R.string.noir_update_method, UpdateMethod.entries, settings.method,
                about = stringResource(settings.method.about),
                label = { stringResource(it.title) },
            ) { method -> onChange { it.copy(method = method) } }
        }
        if (settings.method == UpdateMethod.SYSTEM && !mayInstall) add {
            Action(Icons.Rounded.Warning, R.string.noir_update_allow, R.string.noir_update_allow_desc, onAllow)
        }
        if (settings.method == UpdateMethod.SHIZUKU && !shizukuReady) add {
            Action(Icons.Rounded.Warning, R.string.noir_update_shizuku_off, R.string.noir_update_shizuku_off_desc, onShizuku)
        }
        if (settings.method != UpdateMethod.BROWSER) {
            add {
                Toggle(Icons.Rounded.Autorenew, R.string.noir_update_auto, R.string.noir_update_auto_desc, settings.automatic) { on ->
                    // Turning it on again also gives a refused version another chance.
                    onChange { it.copy(automatic = on, tried = "") }
                }
            }
            if (settings.automatic) {
                add {
                    Choice(
                        Icons.Rounded.Timer, R.string.noir_update_wait, listOf(0, 1, 3, 7, 14), settings.waitDays,
                        about = stringResource(R.string.noir_update_wait_desc),
                        label = { waitLabel(it) },
                    ) { days -> onChange { it.copy(waitDays = days) } }
                }
            }
            add {
                Choice(
                    Icons.Rounded.Inventory2, R.string.noir_update_keep, listOf(1, 2, 3, 5, 10), settings.keepBackups,
                    about = stringResource(R.string.noir_update_keep_desc),
                    label = { it.toString() },
                ) { keep -> onChange { it.copy(keepBackups = keep) } }
            }
        }
    })
}

@Composable
private fun waitLabel(days: Int) = stringResource(
    when (days) {
        0 -> R.string.noir_update_wait_none
        1 -> R.string.auto_backup_period_1d
        3 -> R.string.auto_backup_period_3d
        7 -> R.string.auto_backup_period_1w
        else -> R.string.noir_update_wait_2w
    },
)

@Composable
private fun <T> Choice(
    icon: ImageVector, @StringRes title: Int, options: List<T>, selected: T, about: String,
    label: @Composable (T) -> String, onSelect: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        SettingsItem(
            headlineContent = { Text(stringResource(title)) },
            supportingContent = {
                Column {
                    Text(label(selected), color = MaterialTheme.colorScheme.primary)
                    Text(about)
                }
            },
            leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
            modifier = Modifier.clickable { expanded = true },
        )
        NoirDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                NoirDropdownMenuItem(
                    text = { Text(label(option)) },
                    onClick = { onSelect(option); expanded = false },
                    leadingIcon = {
                        if (option == selected) Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary)
                    },
                )
            }
        }
    }
}

@Composable
private fun Toggle(
    icon: ImageVector, @StringRes title: Int, @StringRes about: Int, on: Boolean, alarming: Boolean = false, onChange: (Boolean) -> Unit,
) {
    val color = if (alarming) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    SettingsItem(
        headlineContent = { Text(stringResource(title)) },
        supportingContent = { Text(stringResource(about), color = if (alarming) color else Color.Unspecified) },
        leadingContent = { Icon(icon, null, tint = color) },
        trailingContent = { Switch(checked = on, onCheckedChange = onChange) },
        modifier = Modifier.clickable { onChange(!on) },
    )
}

@Composable
private fun Action(icon: ImageVector, @StringRes title: Int, @StringRes about: Int, onClick: () -> Unit) {
    SettingsItem(
        headlineContent = { Text(stringResource(title)) },
        supportingContent = { Text(stringResource(about)) },
        leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.error) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}
