package com.newoether.agora.ui.settings

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import com.newoether.agora.ui.motion.MotionAwareCircularProgressIndicator as CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.ui.common.LocalAgoraHaptics
import com.newoether.agora.viewmodel.ChatViewModel
import com.newoether.agora.util.UpdateInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsAboutPage(viewModel: ChatViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val packageInfo = remember {
        try { context.packageManager.getPackageInfo(context.packageName, 0) } catch (_: Exception) { null }
    }
    val versionName = packageInfo?.versionName ?: "?"
    @Suppress("DEPRECATION")
    val versionCode = packageInfo?.let {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) it.longVersionCode
        else it.versionCode.toLong()
    } ?: 0L
    val upToDateStatus = stringResource(R.string.about_up_to_date, versionName)
    val developerOptionsEnabled by viewModel.settings.developerOptionsEnabled.collectAsState()
    var developerTapCount by rememberSaveable { mutableIntStateOf(0) }
    val haptics = LocalAgoraHaptics.current
    val developerTapsRemainingFormat = stringResource(R.string.developer_options_taps_remaining)
    val developerEnabledMessage = stringResource(R.string.developer_options_enabled_message)
    val developerAlreadyEnabledMessage = stringResource(R.string.developer_options_already_enabled_message)

    val autoUpdateCheck by viewModel.settings.autoUpdateCheck.collectAsState()
    var updateStatus by remember { mutableStateOf<String?>(null) }
    var isChecking by remember { mutableStateOf(false) }
    var showLicenseDialog by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val focusManager = LocalFocusManager.current

    fun openUrl(url: String) {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    fun onVersionTapped() {
        val result = DeveloperModeUnlockPolicy.advance(
            currentTapCount = developerTapCount,
            alreadyEnabled = developerOptionsEnabled,
        )
        developerTapCount = result.tapCount
        when (result.feedback) {
            DeveloperUnlockFeedback.NONE -> haptics.selection()
            DeveloperUnlockFeedback.REMAINING_TAPS -> {
                haptics.selection()
                viewModel.emitSnackbar(
                    String.format(developerTapsRemainingFormat, result.remainingTaps),
                )
            }
            DeveloperUnlockFeedback.ENABLED -> {
                haptics.confirm()
                viewModel.settings.setDeveloperOptionsEnabled(true)
                viewModel.emitSnackbar(developerEnabledMessage)
            }
            DeveloperUnlockFeedback.ALREADY_ENABLED -> {
                haptics.selection()
                viewModel.emitSnackbar(developerAlreadyEnabledMessage)
            }
        }
    }

    if (showLicenseDialog) {
        LicenseDialog(onDismiss = { showLicenseDialog = false })
    }

    CollapsingSettingsScaffold(
        title = stringResource(R.string.about_title),
        onBack = onBack
    ) {
            SettingsGroupColumn {
                // -- App Info --
                SettingsGroup(title = stringResource(R.string.about_info), items = listOf({
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.noir_app_name)) },
                    supportingContent = { Text(NOIR_MEANING) },
                    leadingContent = {
                        Icon(painterResource(R.drawable.ic_notification), contentDescription = null, modifier = Modifier.size(24.dp))
                    },
                )
            }, {
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.about_developer)) },
                    supportingContent = { Text("K80.DEV") },
                    leadingContent = { Icon(Icons.Rounded.Person, contentDescription = null) },
                    trailingContent = { OpensBrowserIcon() },
                    modifier = Modifier.clickable { openUrl(NOIR_DEVELOPER) },
                )
            }, {
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.about_version)) },
                    supportingContent = { Text("v$versionName ($versionCode)") },
                    leadingContent = { Icon(Icons.Rounded.Info, contentDescription = null) },
                    modifier = Modifier.clickable(onClick = ::onVersionTapped),
                )
            }, {
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.noir_based_on)) },
                    supportingContent = { Text(stringResource(R.string.noir_based_on_desc, AGORA_BASE_VERSION)) },
                    leadingContent = { Icon(Icons.Rounded.AccountTree, contentDescription = null) },
                    trailingContent = { OpensBrowserIcon() },
                    modifier = Modifier.clickable { openUrl(AGORA_SOURCE) },
                )
            }, {
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.about_license)) },
                    supportingContent = { Text(stringResource(R.string.about_license_desc)) },
                    leadingContent = { Icon(Icons.Rounded.Policy, contentDescription = null) },
                    modifier = Modifier.clickable { showLicenseDialog = true }
                )
            }))

            // -- Updates --
            SettingsGroup(title = stringResource(R.string.noir_updates), items = buildList {
                add {
                    val updateLabel = if (isChecking) {
                        stringResource(R.string.about_checking)
                    } else {
                        updateStatus ?: stringResource(R.string.about_check_updates)
                    }
                    SettingsItem(
                        headlineContent = {
                            Crossfade(
                                targetState = updateLabel,
                                animationSpec = tween(durationMillis = 250),
                                label = "aboutUpdateLabel",
                            ) { label ->
                                Text(label)
                            }
                        },
                        supportingContent = { Text(stringResource(R.string.about_check_updates_desc)) },
                        leadingContent = {
                            Crossfade(
                                targetState = isChecking,
                                animationSpec = tween(durationMillis = 250),
                                label = "aboutUpdateIcon",
                            ) { checking ->
                                if (checking) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(24.dp),
                                        strokeWidth = 2.5.dp,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                } else {
                                    Icon(
                                        Icons.Rounded.Download,
                                        contentDescription = null,
                                        modifier = Modifier.size(24.dp),
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        },
                        modifier = Modifier.clickable(enabled = !isChecking) {
                            isChecking = true
                            scope.launch {
                                val info = withContext(Dispatchers.IO) { viewModel.checkForUpdates() }
                                if (info != null) {
                                    viewModel.showUpdateDialog(info)
                                } else {
                                    updateStatus = upToDateStatus
                                }
                                isChecking = false
                            }
                        }
                    )
                }
                add {
                    SettingsItem(
                        headlineContent = { Text(stringResource(R.string.about_auto_update)) },
                        supportingContent = { Text(stringResource(R.string.about_auto_update_desc)) },
                        leadingContent = { Icon(Icons.Rounded.Sync, null, tint = MaterialTheme.colorScheme.primary) },
                        trailingContent = {
                            Switch(checked = autoUpdateCheck, onCheckedChange = { viewModel.settings.setAutoUpdateCheck(it) })
                        },
                        modifier = Modifier.clickable { viewModel.settings.setAutoUpdateCheck(!autoUpdateCheck) }
                    )
                }
            })

            // -- Documentation --
            val showDocFab by viewModel.settings.showDocumentationFab.collectAsState()
            SettingsGroup(title = stringResource(R.string.documentation), items = listOf({
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.show_documentation_links)) },
                    supportingContent = { Text(stringResource(R.string.show_documentation_links_desc)) },
                    leadingContent = { Icon(Icons.Rounded.MenuBook, null, tint = MaterialTheme.colorScheme.primary) },
                    trailingContent = {
                        Switch(checked = showDocFab, onCheckedChange = { viewModel.settings.setShowDocumentationFab(it) })
                    },
                    modifier = Modifier.clickable { viewModel.settings.setShowDocumentationFab(!showDocFab) }
                )
            }))

            // -- NOIR --
            SettingsGroup(title = stringResource(R.string.noir_links), items = listOf({
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.noir_source_code)) },
                    supportingContent = { Text("github.com/$NOIR_REPOSITORY") },
                    leadingContent = { Icon(Icons.Rounded.Code, contentDescription = null) },
                    trailingContent = { OpensBrowserIcon() },
                    modifier = Modifier.clickable { openUrl("https://github.com/$NOIR_REPOSITORY/tree/noir-mobile") },
                )
            }, {
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.noir_server)) },
                    supportingContent = { Text("github.com/K80-DEV/noir") },
                    leadingContent = { Icon(Icons.Rounded.Dns, contentDescription = null) },
                    trailingContent = { OpensBrowserIcon() },
                    modifier = Modifier.clickable { openUrl("https://github.com/K80-DEV/noir") },
                )
            }, {
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.about_privacy_policy), modifier = Modifier.padding(vertical = 6.dp)) },
                    leadingContent = { Icon(Icons.Rounded.VerifiedUser, contentDescription = null) },
                    trailingContent = { OpensBrowserIcon() },
                    modifier = Modifier.clickable { openUrl("$NOIR_SOURCE/PRIVACY.md") },
                )
            }))

            // -- The original project --
            SettingsGroup(title = stringResource(R.string.noir_upstream_links), items = listOf({
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.about_website)) },
                    supportingContent = { Text("agora.newoether.com") },
                    leadingContent = { Icon(Icons.Rounded.Language, contentDescription = null) },
                    trailingContent = { OpensBrowserIcon() },
                    modifier = Modifier.clickable { openUrl("https://agora.newoether.com") }
                )
            }, {
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.about_github), modifier = Modifier.padding(vertical = 6.dp)) },
                    leadingContent = { Icon(Icons.Rounded.Code, contentDescription = null) },
                    trailingContent = { OpensBrowserIcon() },
                    modifier = Modifier.clickable { openUrl(AGORA_SOURCE) }
                )
            }, {
                AboutSponsorItem(available = GITHUB_SPONSORS_AVAILABLE, openUrl = ::openUrl)
            }, {
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.about_issue_tracker), modifier = Modifier.padding(vertical = 6.dp)) },
                    leadingContent = { Icon(Icons.Rounded.BugReport, contentDescription = null) },
                    trailingContent = { OpensBrowserIcon() },
                    modifier = Modifier.clickable { openUrl("https://github.com/newo-ether/Agora/issues") }
                )
            }, {
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.about_contribute), modifier = Modifier.padding(vertical = 6.dp)) },
                    leadingContent = { Icon(Icons.Rounded.VolunteerActivism, contentDescription = null) },
                    trailingContent = { OpensBrowserIcon() },
                    modifier = Modifier.clickable { openUrl("https://github.com/newo-ether/Agora/pulls") }
                )
            }))

            // -- Rating Section (title + card as one unit so the title stays tight to the card) --
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.rating_category),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                )
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 1.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 20.dp)
                    ) {
                        RatingForm()
                    }
                }
            }
            }
    }
}

internal const val NOIR_REPOSITORY = "K80-DEV/NOIR-Mobile"
internal const val NOIR_SOURCE = "https://github.com/$NOIR_REPOSITORY/blob/noir-mobile"
/** The Agora release that NOIR was last brought up to date with. Change it together with every merge. */
internal const val AGORA_BASE_VERSION = "2.4.1"
private const val AGORA_SOURCE = "https://github.com/newo-ether/Agora"
private const val NOIR_DEVELOPER = "https://github.com/K80-DEV"
private const val NOIR_MEANING = "Network of Ongoing Intelligence and Recall"

@Composable
private fun OpensBrowserIcon() =
    Icon(Icons.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))

// Enable only once the developer's public GitHub Sponsors listing accepts sponsorships.
private const val GITHUB_SPONSORS_AVAILABLE = false

@Composable
internal fun AboutSponsorItem(available: Boolean, openUrl: (String) -> Unit) {
    SettingsItem(
        headlineContent = { Text(stringResource(R.string.about_sponsor)) },
        supportingContent = {
            Text(if (available) "GitHub Sponsors" else stringResource(R.string.about_sponsor_unavailable))
        },
        leadingContent = { Icon(Icons.Rounded.FavoriteBorder, contentDescription = null) },
        trailingContent = if (available) {
            { Icon(Icons.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp)) }
        } else null,
        modifier = if (available) {
            Modifier.clickable { openUrl("https://github.com/sponsors/newo-ether") }
        } else Modifier,
    )
}
