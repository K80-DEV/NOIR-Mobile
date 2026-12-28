package com.newoether.agora.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Accessibility
import androidx.compose.material.icons.rounded.Adb
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.newoether.agora.R
import com.newoether.agora.phone.PrivilegeApp
import com.newoether.agora.phone.SetupHelp
import com.newoether.agora.phone.SheveryStarter
import com.newoether.agora.ui.components.SecretVisibilityToggle
import com.newoether.agora.ui.components.rememberSecretVisible
import com.newoether.agora.ui.components.secretVisualTransformation
import kotlinx.coroutines.launch

private fun Context.show(intent: Intent) = runCatching { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
private fun web(address: String) = Intent(Intent.ACTION_VIEW, Uri.parse(address))

/** What Shizuku and Shevery are, where to get them, and what Shevery can do for NOIR beyond that. */
@Composable
internal fun SettingsShizukuPage(onBack: () -> Unit) {
    val context = LocalContext.current
    var visit by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        visit++
        onPauseOrDispose { }
    }
    val starter = remember { SheveryStarter(context.applicationContext) }
    val installed = remember(visit) { PrivilegeApp.entries.filter { it.isInstalled(context) } }
    var asking by rememberSaveable { mutableStateOf(false) }
    var helping by rememberSaveable { mutableStateOf(false) }

    @Composable
    fun app(app: PrivilegeApp, name: String, about: String) {
        val here = app in installed
        Line(Icons.Rounded.Adb, name, about, stringResource(if (here) R.string.shizuku_tap_open else R.string.shizuku_tap_get)) {
            val launch = app.launch(context).takeIf { here }
            if (launch == null || !context.show(launch)) context.show(web(app.page))
        }
    }

    CollapsingSettingsScaffold(title = stringResource(R.string.shizuku_page_title), onBack = onBack, scrollState = rememberSettingsScrollState()) {
        SettingsGroupColumn {
            SettingsGroup(title = stringResource(R.string.shizuku_page_title), items = listOf(
                { app(PrivilegeApp.SHIZUKU, "Shizuku", stringResource(R.string.shizuku_about)) },
                { app(PrivilegeApp.SHEVERY, "Shevery", stringResource(R.string.shevery_about)) },
            ))
            SettingsGroup(title = stringResource(R.string.shizuku_which_title), items = listOf(
                { Line(Icons.AutoMirrored.Rounded.HelpOutline, stringResource(R.string.shizuku_which_title), stringResource(R.string.shizuku_page_intro) + "\n\n" + stringResource(R.string.shizuku_which)) },
                { Line(Icons.AutoMirrored.Rounded.MenuBook, stringResource(R.string.shizuku_start_title), stringResource(R.string.shizuku_start)) { context.show(web(PrivilegeApp.GUIDE)) } },
                { Line(Icons.Rounded.AutoAwesome, stringResource(R.string.shizuku_help_title), stringResource(R.string.shizuku_help)) { helping = true } },
                { Line(Icons.Rounded.Security, stringResource(R.string.shizuku_care_title), stringResource(R.string.shizuku_care)) },
            ))
            if (PrivilegeApp.SHEVERY in installed) SettingsGroup(title = "Shevery", items = listOf(
                { Line(Icons.Rounded.Extension, stringResource(R.string.shevery_modules_title), stringResource(R.string.shevery_modules)) },
                {
                    val state = remember(visit) { if (!starter.isOn) R.string.shevery_start_desc else if (starter.wasRefused) R.string.shevery_start_refused else R.string.shevery_start_on }
                    Line(Icons.Rounded.PlayArrow, stringResource(R.string.shevery_start_title), stringResource(state)) { asking = true }
                },
                {
                    Line(Icons.Rounded.Accessibility, stringResource(R.string.shevery_keep_title), stringResource(R.string.shevery_keep)) {
                        val list = Intent("com.hamondev.shevery.action.ACCESSIBILITY_MANAGER").setPackage(PrivilegeApp.SHEVERY.packageName)
                        if (!context.show(list)) PrivilegeApp.SHEVERY.launch(context)?.let(context::show)
                    }
                },
            ))
        }
    }
    if (helping) {
        val scope = rememberCoroutineScope()
        val request = stringResource(R.string.shizuku_help_request)
        AlertDialog(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            onDismissRequest = { helping = false },
            title = { Text(stringResource(R.string.shizuku_help_title), fontWeight = FontWeight.Bold) },
            text = { Text(stringResource(R.string.shizuku_help_info)) },
            confirmButton = {
                TextButton({
                    helping = false
                    scope.launch { SetupHelp.start(context, request) }
                }) { Text(stringResource(R.string.onboarding_continue)) }
            },
            dismissButton = { TextButton({ helping = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (asking) SheveryTokenDialog(starter.isOn, onClose = { asking = false }) { token ->
        starter.set(token).also { if (it) { asking = false; visit++ } }
    }
}

@Composable
private fun Line(icon: ImageVector, title: String, about: String, action: String? = null, onClick: (() -> Unit)? = null) {
    SettingsItem(
        headlineContent = { Text(title) },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(about)
                if (action != null) Text(action, color = MaterialTheme.colorScheme.primary)
            }
        },
        leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
        modifier = if (onClick == null) Modifier else Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun SheveryTokenDialog(isOn: Boolean, onClose: () -> Unit, onSet: (String?) -> Boolean) {
    // Not saved with the screen: it is a secret.
    var token by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.shevery_start_title), fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.shevery_start_info))
                var visible by rememberSecretVisible()
                OutlinedTextField(
                    token, { token = it; failed = false }, label = { Text(stringResource(R.string.shevery_token)) }, singleLine = true, isError = failed,
                    visualTransformation = secretVisualTransformation(visible),
                    trailingIcon = { SecretVisibilityToggle(visible) { visible = !visible } }, modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { TextButton({ failed = !onSet(token) }, enabled = token.isNotBlank()) { Text(stringResource(R.string.save)) } },
        dismissButton = {
            if (isOn) TextButton({ onSet(null) }) { Text(stringResource(R.string.shevery_start_off)) }
            else TextButton(onClose) { Text(stringResource(R.string.cancel)) }
        },
    )
}
