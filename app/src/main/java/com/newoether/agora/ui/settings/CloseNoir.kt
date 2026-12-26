package com.newoether.agora.ui.settings

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Process
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.newoether.agora.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Ends everything of NOIR that runs now. Android starts it again for a task, a message or a tap. */
internal suspend fun closeCompletely(context: Context, end: () -> Unit = { Process.killProcess(Process.myPid()) }) {
    val app = context.applicationContext
    val services = runCatching { app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_SERVICES).services }.getOrNull().orEmpty()
    // Otherwise Android would start some of them again at once.
    for (service in services) runCatching { app.stopService(Intent().setClassName(app.packageName, service.name)) }
    app.getSystemService(ActivityManager::class.java)?.appTasks?.forEach { runCatching { it.finishAndRemoveTask() } }
    // Time to write down what is on the way to the disk.
    delay(700)
    end()
}

@Composable
internal fun CloseNoirItem() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf(false) }
    SettingsItem(
        headlineContent = { Text(stringResource(R.string.close_noir)) }, supportingContent = { Text(stringResource(R.string.close_noir_desc)) },
        leadingContent = { Icon(Icons.Rounded.PowerSettingsNew, null, tint = MaterialTheme.colorScheme.primary) }, modifier = Modifier.clickable { asking = true },
    )
    if (asking) AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer, onDismissRequest = { asking = false },
        title = { Text(stringResource(R.string.close_noir)) }, text = { Text(stringResource(R.string.close_noir_ask)) },
        confirmButton = { TextButton({ asking = false; scope.launch(kotlinx.coroutines.NonCancellable) { closeCompletely(context) } }) { Text(stringResource(R.string.notebook_close)) } },
        dismissButton = { TextButton({ asking = false }) { Text(stringResource(R.string.cancel)) } },
    )
}
