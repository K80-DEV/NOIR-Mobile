package com.newoether.agora.sync.noir

import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

internal class NoirAccount(val api: NoirSyncApi, val id: String, val username: String, val saved: Boolean)

/** [chats] holds IDs, [items] the names of account data. */
internal data class NoirReview(val chats: Set<String> = emptySet(), val items: List<String> = emptyList())

/** [finished] counts the automatic syncs, so that an open page knows when to show the result. */
internal data class NoirAutoSyncStatus(val running: Boolean = false, val finished: Int = 0, val review: NoirReviewException? = null)

internal class NoirBrowserAnswer(val code: String)

internal enum class NoirAnswer { SENT, GONE, FAILED }

/**
 * The NOIR server this phone is signed in to. It lives as long as the process, so chats sync and
 * command requests arrive wherever the user is in the app.
 */
internal class NoirConnection(
    val sync: NoirSyncCoordinator,
    private val store: NoirSessionStore,
    private val localIds: suspend () -> List<String>,
    scope: CoroutineScope,
    foreground: StateFlow<Boolean>,
    private val onAgentName: suspend (String) -> Unit = {},
    private val syncEvery: Long = 120_000,
    private val retryFirst: Long = 2_000,
    private val syncTasks: suspend () -> Unit = {},
) {
    private val _account = MutableStateFlow<NoirAccount?>(null)
    val account: StateFlow<NoirAccount?> = _account.asStateFlow()

    /** The session ended on the server, for example because the password changed. */
    private val _expired = MutableStateFlow(false)
    val expired: StateFlow<Boolean> = _expired.asStateFlow()

    private val _approvals = MutableStateFlow<List<NoirApproval>>(emptyList())
    val approvals: StateFlow<List<NoirApproval>> = _approvals.asStateFlow()

    /** Requests that the user put aside with Later. They stay answerable on the sync page. */
    private val _postponed = MutableStateFlow<Set<String>>(emptySet())
    val postponed: StateFlow<Set<String>> = _postponed.asStateFlow()

    /** False when this account may not decide about commands. */
    private val _mayApprove = MutableStateFlow(true)
    val mayApprove: StateFlow<Boolean> = _mayApprove.asStateFlow()

    /** Whether commands run without a question. Null when the server does not offer the choice. */
    private val _allowAll = MutableStateFlow<Boolean?>(null)
    val allowAll: StateFlow<Boolean?> = _allowAll.asStateFlow()

    private val _background = MutableStateFlow(store.backgroundApprovals)
    val background: StateFlow<Boolean> = _background.asStateFlow()

    /** Requests arrive through a push app, so this class needs no connection while the app is closed. */
    private val _pushReady = MutableStateFlow(store.pushReady)
    val pushReady: StateFlow<Boolean> = _pushReady.asStateFlow()

    private val _autoSync = MutableStateFlow(store.autoSync)
    val autoSync: StateFlow<Boolean> = _autoSync.asStateFlow()

    /** What the user still has to decide. Kept until they do, or until a new full sync no longer finds it. */
    private val _review = MutableStateFlow(NoirReview())
    val review: StateFlow<NoirReview> = _review.asStateFlow()

    /** By Android chat ID. Empty while signed out. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val chatStatus: Flow<Map<String, NoirChatStatus>> = account.flatMapLatest { signedIn ->
        if (signedIn == null) flowOf(emptyMap())
        else combine(sync.status(signedIn.id), review) { chats, open ->
            chats + chats.keys.filter { it in open.chats }.associateWith { NoirChatStatus.CHOICE }
        }
    }

    fun addReview(found: NoirReviewException) =
        _review.update { NoirReview(it.chats + found.chats, found.items.ifEmpty { it.items }) }

    fun replaceReview(found: NoirReviewException?, withItems: Boolean) =
        _review.update { NoirReview(found?.chats.orEmpty(), if (withItems) found?.items.orEmpty() else it.items) }

    fun settle(vararg chats: String?) = _review.update { it.copy(chats = it.chats - chats.filterNotNull().toSet()) }

    fun settleItems() = _review.update { it.copy(items = emptyList()) }

    private val _autoStatus = MutableStateFlow(NoirAutoSyncStatus())
    val autoStatus: StateFlow<NoirAutoSyncStatus> = _autoStatus.asStateFlow()

    private val restored = CompletableDeferred<Unit>()
    val lastServer: NoirServer? get() = store.lastServer

    init {
        scope.launch(Dispatchers.IO) {
            try {
                store.session?.let { saved ->
                    val api = NoirSyncApi.connect(saved.server.address, saved.server.certificateBytes())
                    api.sessionToken = saved.token
                    sync.secrets.show(saved.account)
                    _account.value = NoirAccount(api, saved.account, saved.server.username, saved = true)
                }
            } catch (failure: Exception) {
                // For example the certificate ran out. The sign-in page then asks for a new one.
                DebugLog.w(TAG, "The saved NOIR session could not be used", failure)
            } finally {
                restored.complete(Unit)
            }
        }
        scope.launch {
            combine(_account, foreground, _background, _mayApprove, _pushReady) { account, visible, background, may, push ->
                when {
                    account == null || !may || !(visible || background) -> null to false
                    visible || !push -> account to true
                    else -> account to false
                }
            }.distinctUntilChanged().collectLatest { (account, watch) ->
                when {
                    account == null -> _approvals.value = emptyList()
                    watch -> watchApprovals(account)
                    else -> dropExpired()
                }
            }
        }
        scope.launch {
            var opened = false
            combine(_account, foreground, _autoSync) { account, visible, auto -> account.takeIf { auto } to visible }
                .distinctUntilChanged().collectLatest { (account, visible) ->
                    opened = opened || visible
                    if (account != null && opened) syncAutomatically(account, visible)
                }
        }
    }

    suspend fun awaitRestored() = restored.await()

    suspend fun signIn(address: String, certificate: ByteArray?, username: String, password: String, stay: Boolean): NoirPage {
        val api = withContext(Dispatchers.IO) { NoirSyncApi.connect(address, certificate) }
        waiting = null
        val page = try {
            api.signIn(username, password)
        } catch (failure: NoirHttpException) {
            failure.second?.let { waiting = Waiting(api, certificate, username, password, stay, it) }
            throw failure
        }
        return signedIn(api, certificate, username, password, stay, page)
    }

    private class Waiting(val api: NoirSyncApi, val certificate: ByteArray?, val username: String, val password: String,
        val stay: Boolean, val step: NoirSecondStep)

    private var waiting: Waiting? = null

    /** Goes on after [signIn] failed with a [NoirSecondStep]. */
    suspend fun secondStep(code: String): NoirPage {
        val now = checkNotNull(waiting)
        val page = now.api.secondStep(now.step, code)
        waiting = null
        return signedIn(now.api, now.certificate, now.username, now.password, now.stay, page)
    }

    fun dropSecondStep() { waiting = null }

    private class Browser(val api: NoirSyncApi, val certificate: ByteArray?, val stay: Boolean, val verifier: String, val state: String)

    private var browser: Browser? = null
    private val _browserAnswer = MutableStateFlow<NoirBrowserAnswer?>(null)

    /** What the browser sent back, until the sign-in page has used it. */
    val browserAnswer: StateFlow<NoirBrowserAnswer?> = _browserAnswer.asStateFlow()

    /** Returns the page that the browser has to open. */
    suspend fun startBrowser(address: String, certificate: ByteArray?, stay: Boolean): String {
        val api = withContext(Dispatchers.IO) { NoirSyncApi.connect(address, certificate) }
        val verifier = secret()
        val started = Browser(api, certificate, stay, verifier, secret())
        browser = started
        _browserAnswer.value = null
        val hash = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())
        return api.browserPage(url64(hash), started.state)
    }

    fun browserReturned(code: String?, state: String?) {
        // Any app and any page can open the link, so only the answer to this sign-in counts.
        if (code != null && state != null && state == browser?.state) _browserAnswer.value = NoirBrowserAnswer(code)
    }

    suspend fun finishBrowser(answer: NoirBrowserAnswer): NoirPage? {
        val now = browser ?: return null
        browser = null
        _browserAnswer.value = null
        val (username, page) = now.api.fromBrowser(answer.code, now.verifier)
        return signedIn(now.api, now.certificate, username, null, now.stay, page)
    }

    private fun secret() = url64(ByteArray(32).also(SecureRandom()::nextBytes))

    private fun url64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private suspend fun signedIn(api: NoirSyncApi, certificate: ByteArray?, username: String, password: String?, stay: Boolean,
        page: NoirPage): NoirPage {
        val saved = withContext(Dispatchers.IO) {
            store.save(NoirSavedSession(NoirServer.of(api.address, certificate, username), page.account,
                checkNotNull(api.sessionToken)), stay)
        }
        if (!saved) setBackground(false)
        _expired.value = false
        _mayApprove.value = true
        sync.secrets.show(page.account)
        // Without a password, for example after a passkey, key sync asks for it on its own page.
        if (password != null && sync.secrets.state.value.on) allowSecretsAgain(api, page.account, password)
        _account.value = NoirAccount(api, page.account, username, saved)
        noteAgent(page)
        return page
    }

    /** The user has just typed the password, so key sync does not have to ask for it a second time. */
    private suspend fun allowSecretsAgain(api: NoirSyncApi, account: String, password: String) = try {
        sync.secrets.turnOn(api, account, password)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        DebugLog.w(TAG, "Key sync could not go on after the sign-in", failure)
    }

    /** Notifications use the name of the agent on the server unless the user chose another one. */
    suspend fun noteAgent(page: NoirPage) {
        page.agent?.takeIf { it.isNotBlank() }?.let { onAgentName(it) }
    }

    suspend fun setAllowAll(on: Boolean) {
        val account = checkNotNull(_account.value)
        account.api.allowAll(on)
        _allowAll.value = on
    }

    suspend fun signOut() {
        val account = _account.value ?: return
        forget(account)
        // The phone is signed out even if NOIR cannot be reached now.
        account.api.signOut()
    }

    /** Handles a failure of any request of [account]. Returns true if the session had ended. */
    fun checkSession(account: NoirAccount, failure: Exception): Boolean {
        if ((failure as? NoirHttpException)?.status != HTTP_SIGNED_OUT) return false
        if (forget(account)) _expired.value = true
        return true
    }

    private fun forget(account: NoirAccount): Boolean {
        if (!_account.compareAndSet(account, null)) return false
        store.forgetSession()
        sync.secrets.show(null)
        _approvals.value = emptyList()
        _postponed.value = emptySet()
        _allowAll.value = null
        _autoStatus.update { NoirAutoSyncStatus(finished = it.finished) }
        _review.value = NoirReview()
        return true
    }

    fun setBackground(on: Boolean) {
        store.backgroundApprovals = on
        _background.value = on
    }

    fun setPushReady(on: Boolean) { _pushReady.value = on }

    /** A request that a push message announced. Opening the app replaces it with what the server says. */
    fun pushed(request: NoirApproval) = _approvals.update { all -> all.filterNot { it.id == request.id } + request }

    /** Without a connection nobody tells when a request ends, so its own time counts. */
    private suspend fun dropExpired(): Unit = _approvals.collectLatest { waiting ->
        val next = waiting.minOfOrNull { it.left } ?: return@collectLatest
        delay(next.coerceAtLeast(1) * 1000L)
        _approvals.update { all -> all.map { it.copy(left = it.left - next) }.filter { it.left > 0 } }
    }

    fun setAutoSync(on: Boolean) {
        store.autoSync = on
        _autoSync.value = on
    }

    fun postpone(id: String) = _postponed.update { it + id }

    fun showPostponed() { _postponed.value = emptySet() }

    /** Sends the decision about the command that the user saw. NOIR accepts one answer per request. */
    suspend fun answer(id: String, approve: Boolean, always: Boolean = false): NoirAnswer {
        restored.await()
        val account = _account.value ?: return NoirAnswer.FAILED
        return try {
            account.api.decide(id, approve, always, lasting = _approvals.value.any { it.id == id && it.lasting })
            _approvals.update { all -> all.filterNot { it.id == id } }
            NoirAnswer.SENT
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            checkSession(account, failure)
            if ((failure as? NoirHttpException)?.status == HTTP_GONE) {
                _approvals.update { all -> all.filterNot { it.id == id } }
                NoirAnswer.GONE
            } else NoirAnswer.FAILED
        }
    }

    private suspend fun watchApprovals(account: NoirAccount) {
        var pause = retryFirst
        // The first request returns at once, so that the page shows what applies to this account.
        var wait = 0
        while (true) {
            val known = _approvals.value.map { it.id }
            val started = System.nanoTime()
            try {
                val reply = account.api.approvals(known, wait)
                val waiting = reply.approvals
                _allowAll.value = reply.allowAll.takeIf { reply.canAllowAll }
                _approvals.value = waiting
                _postponed.update { postponed -> postponed.filterTo(mutableSetOf()) { id -> waiting.any { it.id == id } } }
                pause = retryFirst
                // A NOIR server without the wait answers at once. Do not ask it without a break.
                if (wait > 0 && waiting.map { it.id }.toSet() == known.toSet() && System.nanoTime() - started < 1_000_000_000L) delay(5_000)
                wait = WAIT_SECONDS
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (checkSession(account, failure)) return
                if ((failure as? NoirHttpException)?.status == HTTP_FORBIDDEN) {
                    _approvals.value = emptyList()
                    _mayApprove.value = false
                    return
                }
                delay(pause)
                pause = (pause * 2).coerceAtMost(60_000)
                val passed = ((System.nanoTime() - started) / 1_000_000_000L).toInt()
                _approvals.update { all -> all.map { it.copy(left = it.left - passed) }.filter { it.left > 0 } }
            }
        }
    }

    /** Whether the user left [part] out of the sync. */
    fun leavesOut(part: NoirSyncPart): Boolean = !sync.parts.syncs(part)

    /** The chats that have another id on the server of [account]. */
    suspend fun names(account: NoirAccount): Map<String, String> =
        sync.links(account.id).filter { it.localId != it.remoteId }.associate { it.localId to it.remoteId }

    /** Repeats while the app is visible. Leaving the app starts one last pass with the newest messages. */
    private suspend fun syncAutomatically(account: NoirAccount, visible: Boolean) {
        var withLibrary = visible
        while (true) {
            _autoStatus.update { it.copy(running = true) }
            var review: NoirReviewException? = null
            val library = withLibrary
            try {
                sync.syncParts(account.api, account.id)
                syncTasks()
                sync.syncAll(account.api, account.id, localIds(), withLibrary)
                withLibrary = false
                replaceReview(null, library)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (checkSession(account, failure)) return
                review = failure as? NoirReviewException
                review?.let { replaceReview(it, library) }
                DebugLog.w(TAG, "Automatic NOIR sync did not finish", failure)
            } finally {
                _autoStatus.update { NoirAutoSyncStatus(false, it.finished + 1, review) }
            }
            if (!visible) return
            delay(syncEvery)
        }
    }

    private companion object {
        const val TAG = "NoirConnection"
        const val WAIT_SECONDS = 25
        const val HTTP_SIGNED_OUT = 401
        const val HTTP_FORBIDDEN = 403
        const val HTTP_GONE = 409
    }
}
