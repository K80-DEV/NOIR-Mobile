package com.newoether.agora.ui.settings.datacontrol

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import com.newoether.agora.AgoraApplication
import com.newoether.agora.R
import com.newoether.agora.sync.noir.NoirAccount
import com.newoether.agora.sync.noir.NoirApprovalService
import com.newoether.agora.sync.noir.NoirBinding
import com.newoether.agora.sync.noir.NoirConnection
import com.newoether.agora.sync.noir.NoirConversation
import com.newoether.agora.sync.noir.NoirPage
import com.newoether.agora.sync.noir.NoirReviewException
import com.newoether.agora.sync.noir.NoirCertificate
import com.newoether.agora.sync.noir.NoirSyncApi
import com.newoether.agora.ui.components.SecretVisibilityToggle
import com.newoether.agora.ui.components.rememberSecretVisible
import com.newoether.agora.ui.components.secretVisualTransformation
import com.newoether.agora.ui.settings.GuardedAnimatedContent
import com.newoether.agora.ui.settings.PeerSyncPage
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

@OptIn(ExperimentalMaterial3Api::class)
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
        noir.signIn(address, found.encoded.takeUnless { found.trusted }, username.trim(), password, staySignedIn)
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

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (choosing) R.string.noir_sync_choose else R.string.noir_sync_title)) },
                navigationIcon = {
                    IconButton(onClick = { if (choosing) choosing = false else onBack() }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.noir_sync_back))
                    }
                },
            )
        },
    ) { padding ->
        val account = signedIn?.id
        val connection = signedIn?.api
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
        val activePage = page
        if (connection == null || account == null) {
            Column(
                Modifier.padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (expired) Text(stringResource(R.string.noir_signed_out), color = MaterialTheme.colorScheme.error)
                Text(stringResource(R.string.noir_sync_description))
                OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(),
                    enabled = !busy, singleLine = true, label = { Text(stringResource(R.string.noir_sync_address)) })
                TextButton(enabled = !busy, onClick = { certificatePicker.launch(arrayOf("*/*")) }) {
                    Text(stringResource(if (certificate == null) R.string.noir_sync_certificate_pick
                    else R.string.noir_sync_certificate_selected))
                }
                Text(stringResource(R.string.noir_sync_certificate_info), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(username, { username = it }, Modifier.fillMaxWidth(),
                    enabled = !busy, singleLine = true, label = { Text(stringResource(R.string.noir_sync_username)) })
                OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(),
                    enabled = !busy, singleLine = true, visualTransformation = secretVisualTransformation(passwordVisible),
                    trailingIcon = { SecretVisibilityToggle(passwordVisible) { passwordVisible = !passwordVisible } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    label = { Text(stringResource(R.string.noir_sync_password)) })
                NoirSwitch(R.string.noir_stay_signed_in, null, staySignedIn, !busy) { staySignedIn = it }
                Button(
                    enabled = !busy && address.isNotBlank() && username.isNotBlank() && password.isNotEmpty(),
                    onClick = { work { signIn() } },
                ) { Text(stringResource(R.string.noir_sync_sign_in)) }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        } else {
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
                                changed = noir.sync.syncLibrary(connection, account, keep)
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
            if (choosing) return@Scaffold NoirChoicesList(
                choices, review.items, busy, error, Modifier.padding(padding),
            ) { options = it }
            LazyColumn(Modifier.padding(padding).fillMaxSize()) {
                if (choices.isNotEmpty()) item { NoirChoicesRow(choices.size) {
                    error = null
                    changed = null
                    choosing = true
                } }
                item {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Text(connection.address, style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(R.string.noir_sync_limit), style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(enabled = !busy, onClick = { work {
                                signedIn?.let { loadFirst(it) }
                            } }) { Text(stringResource(R.string.noir_sync_refresh)) }
                            TextButton(enabled = !busy, onClick = { work {
                                noir.signOut()
                            } }) { Text(stringResource(R.string.noir_sync_sign_out)) }
                        }
                        NoirConnectionOptions(noir, signedIn?.saved == true) { on -> work { noir.setAllowAll(on) } }
                        Button(enabled = !busy && page != null && local != null, onClick = { work {
                            try {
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
                        } }) { Text(stringResource(R.string.noir_sync_all)) }
                        TextButton(enabled = !busy && page != null, onClick = { work {
                            changed = noir.sync.syncLibrary(connection, account)
                            noir.settleItems()
                        } }) { Text(stringResource(R.string.noir_sync_library)) }
                        if (busy || autoSync.running) LinearProgressIndicator(Modifier.fillMaxWidth())
                        (error ?: autoSync.review?.message?.takeIf { choices.isNotEmpty() })?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        changed?.let {
                            Text(if (it == 0) stringResource(R.string.noir_sync_current)
                            else pluralStringResource(R.plurals.noir_sync_updated, it, it))
                        }
                    }
                }
                item { NoirSyncHeading(R.string.noir_sync_device) }
                items(local.orEmpty(), key = { "local:${it.id}" }) { chat ->
                    val linked = localLinks[chat.id]?.linked == true
                    ListItem(
                        headlineContent = { Text(chat.title) },
                        trailingContent = { Row {
                            if (linked || chat.id in review.chats) TextButton(enabled = !busy, onClick = {
                                options = NoirChatOptions(chat.id, chat.title, onPhone = true)
                            }) { Text(stringResource(R.string.noir_sync_options)) }
                            TextButton(enabled = !busy, onClick = { work {
                                changed = noir.sync.syncLocal(connection, account, chat.id)
                                links = noir.sync.links(account)
                                val first = connection.list()
                                check(first.account == account)
                                remote = first.items
                                page = first
                            } }) { Text(stringResource(if (linked) R.string.noir_sync_now else R.string.noir_sync_publish)) }
                        } },
                    )
                }
                item { NoirSyncHeading(R.string.noir_sync_server) }
                items(remote, key = { "remote:${it.id}" }) { chat ->
                    val linked = remoteLinks[chat.id]?.linked == true
                    ListItem(
                        headlineContent = { Text(chat.title) },
                        trailingContent = { Row {
                            // A chat that is also on the phone has its options in the list above.
                            if (linked && remoteLinks[chat.id]?.localId !in localIds) TextButton(enabled = !busy, onClick = {
                                options = NoirChatOptions(chat.id, chat.title, onPhone = false)
                            }) { Text(stringResource(R.string.noir_sync_options)) }
                            TextButton(enabled = !busy, onClick = { work {
                                changed = noir.sync.syncRemote(connection, account, chat.id)
                                links = noir.sync.links(account)
                            } }) { Text(stringResource(if (linked) R.string.noir_sync_now else R.string.noir_sync_pull)) }
                        } },
                    )
                }
                activePage?.next?.let { cursor ->
                    item {
                        TextButton(enabled = !busy, onClick = { work {
                            val next = connection.list(cursor)
                            check(next.account == account)
                            remote = (remote + next.items).distinctBy { it.id }
                            page = next
                        } }) { Text(stringResource(R.string.noir_sync_more)) }
                    }
                }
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
    if (waiting.isNotEmpty()) Button(onClick = noir::showPostponed) {
        Text(stringResource(R.string.noir_command_waiting, waiting.size))
    }
    NoirSwitch(R.string.noir_auto_sync, R.string.noir_auto_sync_info, auto) { noir.setAutoSync(it) }
    allowAll?.let { on ->
        NoirSwitch(R.string.noir_command_allow_all, R.string.noir_command_allow_all_info, on) {
            if (it) confirming = true else onAllowAll(false)
        }
    }
    // Without a saved session, nothing would be left to wait for once Android closes the app.
    if (mayApprove && saved) {
        fun turnOn() {
            noir.setBackground(true)
            scope.launch { NoirApprovalService.startIfNeeded(context, noir) }
        }
        val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) turnOn() }
        NoirSwitch(R.string.noir_command_background, R.string.noir_command_background_ask, background) { on ->
            when {
                !on -> noir.setBackground(false)
                NotificationManagerCompat.from(context).areNotificationsEnabled() -> turnOn()
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                else -> context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
            }
        }
        if (background) NoirPushOptions((context.applicationContext as AgoraApplication).requireContainer().noirPush) {
            // Android allows the start of the own connection only now, while the app is visible.
            scope.launch { NoirApprovalService.startIfNeeded(context, noir) }
        }
    }
}

@Composable
private fun NoirSwitch(title: Int, info: Int?, on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = onChange).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(title))
            info?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
        }
        Switch(on, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun NoirSyncHeading(id: Int) {
    HorizontalDivider()
    Text(stringResource(id), Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}
