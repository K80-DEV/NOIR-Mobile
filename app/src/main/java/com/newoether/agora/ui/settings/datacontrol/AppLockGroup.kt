package com.newoether.agora.ui.settings.datacontrol

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Assistant
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.applock.AppLock
import com.newoether.agora.applock.AppLockActivity
import com.newoether.agora.ui.settings.PillTabSwitcher
import com.newoether.agora.ui.settings.SettingsGroup
import com.newoether.agora.ui.settings.SettingsItem

@Composable
internal fun AppLockGroup(lock: AppLock = AppLock.get(LocalContext.current)) {
    val context = LocalContext.current
    val settings by lock.settings.collectAsState()
    val available = AppLock.available(context)
    // Turning it off is what somebody else would do first.
    val confirm = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) lock.change(lock.settings.value.let { now -> now.copy(enabled = !now.enabled) })
    }
    SettingsGroup(title = stringResource(R.string.lock_title), items = buildList {
        add {
            LockSwitch(R.string.lock_title, if (available || settings.enabled) R.string.lock_desc else R.string.lock_none,
                Icons.Rounded.Fingerprint, settings.enabled, available || settings.enabled) { confirm.launch(AppLockActivity.confirm(context)) }
        }
        if (settings.enabled) {
            add {
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.lock_after)) },
                    supportingContent = {
                        PillTabSwitcher(
                            tabs = AppLock.MINUTES.map { if (it == 0) stringResource(R.string.lock_now) else stringResource(R.string.lock_minutes, it) },
                            selectedIndex = AppLock.MINUTES.indexOf(settings.minutes).coerceAtLeast(0),
                            onSelect = { lock.change(settings.copy(minutes = AppLock.MINUTES[it])) },
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    },
                    leadingContent = { Icon(Icons.Rounded.Timer, null, tint = MaterialTheme.colorScheme.primary) },
                )
            }
            add {
                LockSwitch(R.string.lock_assistant, R.string.lock_assistant_desc, Icons.Rounded.Assistant, settings.assistantFree) {
                    lock.change(settings.copy(assistantFree = it))
                }
            }
            add {
                SettingsItem(headlineContent = {
                    Text(stringResource(R.string.lock_info), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                })
            }
        }
    })
}

@Composable
private fun LockSwitch(title: Int, description: Int, icon: ImageVector, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    SettingsItem(
        headlineContent = { Text(stringResource(title)) },
        supportingContent = { Text(stringResource(description)) },
        leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
        trailingContent = { Switch(checked, onCheckedChange = null, enabled = enabled) },
        modifier = Modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
    )
}
