package com.newoether.agora.ui.settings.datacontrol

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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.runtime.Composable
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
import com.newoether.agora.R
import com.newoether.agora.sync.noir.NoirBinding
import com.newoether.agora.sync.noir.NoirConversation
import com.newoether.agora.sync.noir.NoirPage
import com.newoether.agora.sync.noir.NoirReviewException
import com.newoether.agora.sync.noir.NoirSyncApi
import com.newoether.agora.ui.components.SecretVisibilityToggle
import com.newoether.agora.ui.components.rememberSecretVisible
import com.newoether.agora.ui.components.secretVisualTransformation
import com.newoether.agora.ui.settings.GuardedAnimatedContent
import com.newoether.agora.ui.settings.SettingsSecondaryPane
import com.newoether.agora.viewmodel.ChatViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.buffer
import okio.source
import java.io.IOException

@Composable
fun SettingsDataControlPage(viewModel: ChatViewModel, onBack: () -> Unit) {
    var child by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(enabled = child != null) { child = null }
    GuardedAnimatedContent(targetState = child, forward = child != null) { destination ->
        when (destination) {
            "storage" -> SettingsSecondaryPane {
                SettingsStoragePage(viewModel = viewModel, onBack = { child = null })
            }
            "noir" -> SettingsSecondaryPane {
                NoirSyncPage(viewModel = viewModel, onBack = { child = null })
            }
            else -> DataControlRootPage(
                viewModel = viewModel,
                onBack = onBack,
                onOpenStorage = { child = "storage" },
                onOpenNoir = { child = "noir" },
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
    var address by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordVisible by rememberSecretVisible()
    var certificate by remember { mutableStateOf<ByteArray?>(null) }
    var api by remember { mutableStateOf<NoirSyncApi?>(null) }
    var page by remember { mutableStateOf<NoirPage?>(null) }
    var remote by remember { mutableStateOf(emptyList<NoirConversation>()) }
    var links by remember { mutableStateOf(emptyList<NoirBinding>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var changed by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var review by remember { mutableStateOf(emptySet<String>()) }
    var options by remember { mutableStateOf<NoirChatOptions?>(null) }
    val genericError = stringResource(R.string.noir_sync_error)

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
                if (failure is NoirReviewException) review = review + failure.chats
                error = failure.localizedMessage ?: genericError
            } finally {
                busy = false
            }
        }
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
                title = { Text(stringResource(R.string.noir_sync_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.noir_sync_back))
                    }
                },
            )
        },
    ) { padding ->
        val connection = api
        val activePage = page
        if (connection == null || activePage == null) {
            Column(
                Modifier.padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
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
                Button(
                    enabled = !busy && certificate != null && address.isNotBlank() && username.isNotBlank() && password.isNotEmpty(),
                    onClick = { work {
                        val selectedCertificate = checkNotNull(certificate)
                        val candidate = withContext(Dispatchers.IO) {
                            NoirSyncApi.connect(address, selectedCertificate)
                        }
                        val login = candidate.signIn(username.trim(), password)
                        password = ""
                        links = viewModel.noirSync.links(login.account)
                        remote = login.items
                        page = login
                        api = candidate
                    } },
                ) { Text(stringResource(R.string.noir_sync_sign_in)) }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        } else {
            val account = activePage.account
            val localLinks = links.associateBy { it.localId }
            val remoteLinks = links.associateBy { it.remoteId }
            val localIds = local.orEmpty().mapTo(mutableSetOf()) { it.id }
            options?.let { chat ->
                NoirChatOptionsDialog(
                    chat = chat,
                    onDismiss = { options = null },
                    onKeep = { keep ->
                        options = null
                        work {
                            changed = viewModel.noirSync.resolve(connection, account, chat.id, keep)
                            review = review - chat.id
                            links = viewModel.noirSync.links(account)
                        }
                    },
                    onUnlink = {
                        options = null
                        work {
                            viewModel.noirSync.unlink(account, chat.id)
                            review = review - chat.id
                            links = viewModel.noirSync.links(account)
                        }
                    },
                )
            }
            LazyColumn(Modifier.padding(padding).fillMaxSize()) {
                item {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Text(connection.address, style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(R.string.noir_sync_limit), style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(enabled = !busy, onClick = { work {
                                val first = connection.list()
                                check(first.account == account)
                                remote = first.items
                                page = first
                                links = viewModel.noirSync.links(account)
                            } }) { Text(stringResource(R.string.noir_sync_refresh)) }
                            TextButton(enabled = !busy, onClick = { work {
                                try {
                                    connection.signOut()
                                } finally {
                                    api = null
                                    page = null
                                    links = emptyList()
                                    review = emptySet()
                                    remote = emptyList()
                                }
                            } }) { Text(stringResource(R.string.noir_sync_sign_out)) }
                        }
                        Button(enabled = !busy && local != null, onClick = { work {
                            try {
                                changed = viewModel.noirSync.syncAll(connection, account, local.orEmpty().map { it.id })
                            } finally {
                                links = viewModel.noirSync.links(account)
                            }
                            val first = connection.list()
                            check(first.account == account)
                            remote = first.items
                            page = first
                        } }) { Text(stringResource(R.string.noir_sync_all)) }
                        TextButton(enabled = !busy, onClick = { work {
                            changed = viewModel.noirSync.syncLibrary(connection, account)
                        } }) { Text(stringResource(R.string.noir_sync_library)) }
                        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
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
                            if (linked || chat.id in review) TextButton(enabled = !busy, onClick = {
                                options = NoirChatOptions(chat.id, chat.title, onPhone = true)
                            }) { Text(stringResource(R.string.noir_sync_options)) }
                            TextButton(enabled = !busy, onClick = { work {
                                changed = viewModel.noirSync.syncLocal(connection, account, chat.id)
                                links = viewModel.noirSync.links(account)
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
                                changed = viewModel.noirSync.syncRemote(connection, account, chat.id)
                                links = viewModel.noirSync.links(account)
                            } }) { Text(stringResource(if (linked) R.string.noir_sync_now else R.string.noir_sync_pull)) }
                        } },
                    )
                }
                activePage.next?.let { cursor ->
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

@Composable
private fun NoirSyncHeading(id: Int) {
    HorizontalDivider()
    Text(stringResource(id), Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}
