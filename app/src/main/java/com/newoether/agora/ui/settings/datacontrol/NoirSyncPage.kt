package com.newoether.agora.ui.settings.datacontrol

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.ManageAccounts
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.net.toUri
import com.newoether.agora.NoirApplication
import com.newoether.agora.R
import com.newoether.agora.sync.noir.NoirAccount
import com.newoether.agora.sync.noir.NoirApprovalService
import com.newoether.agora.sync.noir.NoirBinding
import com.newoether.agora.sync.noir.NoirConnection
import com.newoether.agora.sync.noir.NoirConversation
import com.newoether.agora.sync.noir.NoirHttpException
import com.newoether.agora.sync.noir.NoirPage
import com.newoether.agora.sync.noir.NoirReviewException
import com.newoether.agora.sync.noir.NoirCertificate
import com.newoether.agora.sync.noir.NoirSecondStep
import com.newoether.agora.sync.noir.NoirSyncApi
import com.newoether.agora.ui.components.SecretVisibilityToggle
import com.newoether.agora.ui.components.rememberSecretVisible
import com.newoether.agora.ui.components.secretVisualTransformation
import com.newoether.agora.ui.settings.CollapsingSettingsLazyScaffold
import com.newoether.agora.ui.settings.CollapsingSettingsScaffold
import com.newoether.agora.ui.settings.GuardedAnimatedContent
import com.newoether.agora.ui.settings.PeerSyncPage
import com.newoether.agora.ui.settings.SettingsGroup
import com.newoether.agora.ui.settings.SettingsGroupColumn
import com.newoether.agora.ui.settings.SettingsItem
import com.newoether.agora.ui.settings.SettingsSecondaryPane
import com.newoether.agora.viewmodel.ChatViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.buffer
import okio.source
import java.io.IOException
import javax.net.ssl.SSLException

@Composable
fun SettingsDataControlPage(viewModel: ChatViewModel, onBack: () -> Unit) {
    var child by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(enabled = child != null) { child = null }
    GuardedAnimatedContent(targetState = child, forward = child != null) { destination ->
        when (destination) {
            "storage" -> SettingsSecondaryPane {
                SettingsStoragePage(viewModel = viewModel, onBack = { child = null })
            }
            "peer" -> SettingsSecondaryPane {
                PeerSyncPage(viewModel = viewModel, onBack = { child = null })
            }
            else -> DataControlRootPage(
                viewModel = viewModel,
                onBack = onBack,
                onOpenStorage = { child = "storage" },
                onOpenPeer = { child = "peer" },
            )
        }
    }
}

@Composable
internal fun NoirSyncPage(viewModel: ChatViewModel, onBack: () -> Unit) {
    val local by viewModel.conversations.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val noir = viewModel.noir
    val signedIn by noir.account.collectAsState()
    val expired by noir.expired.collectAsState()
    val autoSync by noir.autoStatus.collectAsState()
    val known = remember { noir.lastServer }
    var address by remember { mutableStateOf(known?.address.orEmpty()) }
    var username by remember { mutableStateOf(known?.username.orEmpty()) }
    var staySignedIn by remember { mutableStateOf(true) }
    var password by remember { mutableStateOf("") }
    var passwordVisible by rememberSecretVisible()
    var certificate by remember { mutableStateOf(known?.certificateBytes()) }
    var offered by remember { mutableStateOf<NoirCertificate?>(null) }
    var confirmedAddress by remember { mutableStateOf(known?.takeIf { it.certificate.isEmpty() }?.address) }
    var page by remember { mutableStateOf<NoirPage?>(null) }
    var remote by remember { mutableStateOf(emptyList<NoirConversation>()) }
    var links by remember { mutableStateOf(emptyList<NoirBinding>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var changed by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    val review by noir.review.collectAsState()
    var choosing by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = choosing) { choosing = false }
    var options by remember { mutableStateOf<NoirChatOptions?>(null) }
    val genericError = stringResource(R.string.noir_sync_error)
    val certificateChanged = stringResource(R.string.noir_certificate_changed)
    val noBrowser = stringResource(R.string.noir_no_browser)
    var secondStep by remember { mutableStateOf<NoirSecondStep?>(null) }
    var passkey by remember { mutableStateOf(false) }

    fun work(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        changed = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (failure is NoirReviewException) noir.addReview(failure)
                val http = failure as? NoirHttpException
                if (http?.again == true) secondStep = null
                if (http?.second != null) {
                    secondStep = http.second
                    return@launch
                }
                val ended = noir.account.value?.let { noir.checkSession(it, failure) } == true
                error = when {
                    ended -> null
                    failure is SSLException && signedIn != null -> certificateChanged
                    else -> failure.localizedMessage ?: genericError
                }
            } finally {
                busy = false
            }
        }
    }

    /** The password is sent only to a server that the user confirmed. A public certificate may change later, others not. */
    suspend fun signIn() {
        val found = NoirSyncApi.certificateOf(address)
        val confirmed = if (found.trusted) confirmedAddress == found.address
        else certificate?.let(NoirSyncApi::fingerprint) == NoirSyncApi.fingerprint(found.encoded)
        if (!confirmed) {
            offered = found
            return
        }
        val own = found.encoded.takeUnless { found.trusted }
        if (passkey) {
            val link = noir.startBrowser(address, own, staySignedIn)
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, link.toUri()))
            } catch (_: ActivityNotFoundException) {
                throw IOException(noBrowser)
            }
            return
        }
        noir.signIn(address, own, username.trim(), password, staySignedIn)
        password = ""
    }

    suspend fun loadFirst(account: NoirAccount) {
        val first = account.api.list()
        check(first.account == account.id)
        noir.noteAgent(first)
        remote = first.items
        page = first
        links = noir.sync.links(account.id)
    }

    val browserAnswer by noir.browserAnswer.collectAsState()
    LaunchedEffect(browserAnswer, busy) {
        browserAnswer?.takeIf { !busy }?.let { answer -> work { noir.finishBrowser(answer) } }
    }

    // Also runs when the app was already signed in, and after each automatic sync.
    LaunchedEffect(signedIn) {
        val account = signedIn
        page = null
        if (account == null) choosing = false
        if (account != null) work { loadFirst(account) }
    }
    LaunchedEffect(autoSync.finished) {
        val account = signedIn
        if (account != null && page != null && autoSync.finished > 0) work { loadFirst(account) }
    }

    val certificateError = stringResource(R.string.noir_sync_certificate_error)
    val certificatePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) work {
            certificate = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.source()?.buffer()?.use { source ->
                    check(!source.request(16_385)) { certificateError }
                    source.readByteArray().takeIf { it.isNotEmpty() }
                } ?: throw IOException(certificateError)
            }
        }
    }

    offered?.let { found ->
        NoirCertificateDialog(
            found = found,
            changed = !found.trusted && certificate != null,
            onDismiss = { offered = null },
            onAccept = {
                offered = null
                if (found.trusted) confirmedAddress = found.address else certificate = found.encoded
                work { signIn() }
            },
        )
    }
    if (secondStep != null && signedIn == null) {
        NoirSecondStepPage(
            busy = busy, error = error,
            onBack = { secondStep = null; error = null; noir.dropSecondStep() },
            onCode = { code -> work { noir.secondStep(code); secondStep = null; password = "" } },
        )
        return
    }
    val account = signedIn?.id
    val connection = signedIn?.api
    if (connection == null || account == null) {
        CollapsingSettingsScaffold(title = stringResource(R.string.noir_sync_title), onBack = onBack) {
            SettingsGroupColumn {
                if (expired) NoirNote(stringResource(R.string.noir_signed_out), isError = true)
                SettingsGroup(title = stringResource(R.string.noir_server), items = listOf({
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(R.string.noir_sync_description), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        NoirField(address, { address = it }, R.string.noir_sync_address, !busy, KeyboardType.Uri)
                        NoirField(username, { username = it }, R.string.noir_sync_username, !busy)
                        NoirField(password, { password = it }, R.string.noir_sync_password, !busy, KeyboardType.Password,
                            secretVisualTransformation(passwordVisible)) {
                            SecretVisibilityToggle(passwordVisible) { passwordVisible = !passwordVisible }
                        }
                    }
                }, {
                    NoirSwitch(Icons.Rounded.Key, R.string.noir_stay_signed_in, null, staySignedIn, !busy) { staySignedIn = it }
                }, {
                    NoirAction(
                        Icons.Rounded.Shield,
                        if (certificate == null) R.string.noir_sync_certificate_pick else R.string.noir_sync_certificate_selected,
                        stringResource(R.string.noir_sync_certificate_info), !busy,
                    ) { certificatePicker.launch(arrayOf("*/*")) }
                }))
                error?.let { NoirNote(it, isError = true) }
                Button(
                    enabled = !busy && address.isNotBlank() && username.isNotBlank() && password.isNotEmpty(),
                    onClick = { passkey = false; work { signIn() } },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) { Text(stringResource(R.string.noir_sync_sign_in)) }
                OutlinedButton(
                    enabled = !busy && address.isNotBlank(),
                    onClick = { passkey = true; work { signIn() } },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) { Text(stringResource(R.string.noir_passkey_sign_in)) }
                NoirNote(stringResource(R.string.noir_passkey_info))
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        return
    }
    val localLinks = links.associateBy { it.localId }
    val remoteLinks = links.associateBy { it.remoteId }
    val localIds = local.orEmpty().mapTo(mutableSetOf()) { it.id }
    val choices = if (local == null) emptyList() else noirChoices(review, local.orEmpty().associate { it.id to it.title },
        remote.associate { it.id to it.title }, links,
        stringResource(R.string.noir_sync_account_data), stringResource(R.string.noir_sync_server))
    options?.let { chat ->
        NoirChatOptionsDialog(
            chat = chat,
            onDismiss = { options = null },
            onKeep = { keep ->
                options = null
                work {
                    if (chat.accountData) {
                        changed = noir.sync.syncAccount(connection, account, keep)
                        noir.settleItems()
                        return@work
                    }
                    changed = noir.sync.resolve(connection, account, chat.id, keep)
                    noir.settle(chat.id, localLinks[chat.id]?.remoteId)
                    links = noir.sync.links(account)
                }
            },
            onUnlink = {
                options = null
                work {
                    noir.sync.unlink(account, chat.id)
                    noir.settle(chat.id, localLinks[chat.id]?.remoteId, remoteLinks[chat.id]?.localId)
                    links = noir.sync.links(account)
                }
            },
        )
    }
    if (choosing) {
        CollapsingSettingsLazyScaffold(title = stringResource(R.string.noir_sync_choose), onBack = { choosing = false }) {
            noirChoicesList(choices, review.items, busy, error) { options = it }
        }
        return
    }
    val ready = !busy && page != null
    CollapsingSettingsLazyScaffold(
        title = stringResource(R.string.noir_sync_title),
        onBack = onBack,
        actions = {
            IconButton(enabled = !busy, onClick = { work { signedIn?.let { loadFirst(it) } } }) {
                Icon(Icons.Rounded.Refresh, stringResource(R.string.noir_sync_refresh), tint = MaterialTheme.colorScheme.onSurface)
            }
        },
    ) {
        item("overview") {
            SettingsGroupColumn {
                if (choices.isNotEmpty()) NoirChoicesRow(choices.size) {
                    error = null
                    changed = null
                    choosing = true
                }
                SettingsGroup(title = stringResource(R.string.noir_server), items = listOf({
                    SettingsItem(
                        headlineContent = { Text(connection.address) },
                        supportingContent = { Text(stringResource(R.string.noir_sync_limit)) },
                        leadingContent = { Icon(Icons.Rounded.Dns, null, tint = MaterialTheme.colorScheme.primary) },
                    )
                }, {
                    NoirAction(Icons.Rounded.Sync, R.string.noir_sync_all, null, ready && local != null) {
                        work {
                            try {
                                noir.sync.syncParts(connection, account)
                                changed = noir.sync.syncAll(connection, account, local.orEmpty().map { it.id })
                                noir.replaceReview(null, withItems = true)
                            } catch (failure: NoirReviewException) {
                                noir.replaceReview(failure, withItems = true)
                                throw failure
                            } finally {
                                links = noir.sync.links(account)
                            }
                            val first = connection.list()
                            check(first.account == account)
                            remote = first.items
                            page = first
                        }
                    }
                }, {
                    NoirAction(Icons.Rounded.ManageAccounts, R.string.noir_sync_library, null, ready) {
                        work {
                            noir.sync.syncParts(connection, account)
                            changed = noir.sync.syncAccount(connection, account)
                            noir.settleItems()
                        }
                    }
                }, {
                    NoirAction(Icons.AutoMirrored.Rounded.Logout, R.string.noir_sync_sign_out, null, !busy) { work { noir.signOut() } }
                }))
                if (busy || autoSync.running) LinearProgressIndicator(Modifier.fillMaxWidth())
                (error ?: autoSync.review?.message?.takeIf { choices.isNotEmpty() })?.let { NoirNote(it, isError = true) }
                changed?.let {
                    NoirNote(if (it == 0) stringResource(R.string.noir_sync_current)
                    else pluralStringResource(R.plurals.noir_sync_updated, it, it))
                }
                NoirPartsOptions(noir.sync.parts)
                NoirSecretsOptions(noir.sync.secrets, !busy,
                    onPassword = { typed -> work {
                        noir.sync.secrets.turnOn(connection, account, typed)
                        changed = noir.sync.syncSecrets(connection, account)
                    } },
                    onOff = { work { noir.sync.secrets.turnOff(connection) } })
                NoirConnectionOptions(noir, signedIn?.saved == true) { on -> work { noir.setAllowAll(on) } }
            }
        }
        val chats = local.orEmpty()
        if (chats.isNotEmpty()) item("local") { NoirListLabel(R.string.noir_sync_device) }
        itemsIndexed(chats, key = { _, it -> "local:${it.id}" }) { index, chat ->
            val linked = localLinks[chat.id]?.linked == true
            NoirChatRow(
                index, chats.size, chat.title, if (linked) R.string.noir_sync_now else R.string.noir_sync_publish, !busy,
                onOptions = if (linked || chat.id in review.chats) ({
                    options = NoirChatOptions(chat.id, chat.title, onPhone = true)
                }) else null,
            ) {
                work {
                    changed = noir.sync.syncLocal(connection, account, chat.id)
                    links = noir.sync.links(account)
                    val first = connection.list()
                    check(first.account == account)
                    remote = first.items
                    page = first
                }
            }
        }
        if (remote.isNotEmpty()) item("remote") { NoirListLabel(R.string.noir_sync_server) }
        itemsIndexed(remote, key = { _, it -> "remote:${it.id}" }) { index, chat ->
            val linked = remoteLinks[chat.id]?.linked == true
            NoirChatRow(
                index, remote.size, chat.title, if (linked) R.string.noir_sync_now else R.string.noir_sync_pull, !busy,
                // A chat that is also on the phone has its options in the list above.
                onOptions = if (linked && remoteLinks[chat.id]?.localId !in localIds) ({
                    options = NoirChatOptions(chat.id, chat.title, onPhone = false)
                }) else null,
            ) {
                work {
                    changed = noir.sync.syncRemote(connection, account, chat.id)
                    links = noir.sync.links(account)
                }
            }
        }
        page?.next?.let { cursor ->
            item("more") {
                TextButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = { work {
                    val next = connection.list(cursor)
                    check(next.account == account)
                    remote = (remote + next.items).distinctBy { it.id }
                    page = next
                } }) { Text(stringResource(R.string.noir_sync_more)) }
            }
        }
    }
}

/** Settings that work without this page being open. */
@Composable
private fun NoirConnectionOptions(noir: NoirConnection, saved: Boolean, onAllowAll: (Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val auto by noir.autoSync.collectAsState()
    val background by noir.background.collectAsState()
    val mayApprove by noir.mayApprove.collectAsState()
    val waiting by noir.approvals.collectAsState()
    val allowAll by noir.allowAll.collectAsState()
    var confirming by remember { mutableStateOf(false) }
    if (confirming) AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = { confirming = false },
        title = { Text(stringResource(R.string.noir_command_allow_all)) },
        text = { Text(stringResource(R.string.noir_command_allow_all_warning)) },
        confirmButton = { TextButton(onClick = {
            confirming = false
            onAllowAll(true)
        }) { Text(stringResource(R.string.noir_command_allow_all)) } },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text(stringResource(R.string.cancel)) } },
    )
    fun turnOn() {
        noir.setBackground(true)
        scope.launch { NoirApprovalService.startIfNeeded(context, noir) }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) turnOn() }
    if (waiting.isNotEmpty()) Button(onClick = noir::showPostponed, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.noir_command_waiting, waiting.size))
    }
    SettingsGroup(title = stringResource(R.string.noir_sync_options), items = buildList {
        add { NoirSwitch(Icons.Rounded.Autorenew, R.string.noir_auto_sync, R.string.noir_auto_sync_info, auto) { noir.setAutoSync(it) } }
        allowAll?.let { on ->
            add {
                NoirSwitch(Icons.Rounded.Terminal, R.string.noir_command_allow_all, R.string.noir_command_allow_all_info, on) {
                    if (it) confirming = true else onAllowAll(false)
                }
            }
        }
        // Without a saved session, nothing would be left to wait for once Android closes the app.
        if (!mayApprove || !saved) return@buildList
        add {
            NoirSwitch(Icons.Rounded.Notifications, R.string.noir_command_background, R.string.noir_command_background_ask, background) { on ->
                when {
                    !on -> noir.setBackground(false)
                    NotificationManagerCompat.from(context).areNotificationsEnabled() -> turnOn()
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else -> context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                }
            }
        }
        if (background) add {
            Box(Modifier.padding(16.dp)) {
                NoirPushOptions((context.applicationContext as NoirApplication).requireContainer().noirPush) {
                    // Android allows the start of the own connection only now, while the app is visible.
                    scope.launch { NoirApprovalService.startIfNeeded(context, noir) }
                }
            }
        }
    })
}
