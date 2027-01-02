package com.newoether.agora.sync.noir

import android.annotation.SuppressLint
import com.newoether.agora.assistant.NoirKinds
import com.newoether.agora.profile.ProfileFields
import com.newoether.agora.data.FaceKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CertificatePinner
import okhttp3.ConnectionSpec
import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resumeWithException

@Serializable
private data class NoirProfile(val fields: ProfileFields)

@Serializable
internal data class NoirMessage(val role: String, val text: String)

@Serializable
internal data class NoirThread(val id: String, val title: String, val revision: String, val messages: List<NoirMessage>)

private const val SANDBOX_LIST_BYTES = 32L * 1024 * 1024

@Serializable
private data class NoirSandboxAnswer(val files: Map<String, List<kotlinx.serialization.json.JsonPrimitive>>, val skipped: List<String> = emptyList(),
    @SerialName("left_out") val leftOut: Int = 0, val id: String = "") {
    fun listing() = NoirSandboxListing(files.mapValues { (_, about) ->
        SandboxFile(about[0].content, about[1].content.toLong(), about[2].content.toLong(), about[3].content.toBoolean())
    }, skipped.toSet(), leftOut, id)
}

internal data class NoirSandboxListing(val files: Map<String, SandboxFile>, val skipped: Set<String>, val leftOut: Int, val id: String)

@Serializable
internal data class NoirConversation(val id: String, val title: String, val revision: String? = null)

@Serializable
internal data class NoirArchiveRevision(
    val revision: String,
    val operation: String? = null,
    /** NOIR added its own changes to the upload, so the phone still has to fetch the result. */
    val merged: Boolean = false,
)

@Serializable
private data class NoirPieceNames(val pieces: List<String>)

@Serializable
private data class NoirMissing(val missing: List<String>)

@Serializable
internal data class NoirPage(
    val account: String,
    val items: List<NoirConversation>,
    val next: String? = null,
    /** What this account calls its agent. */
    val agent: String? = null,
)

/** An encrypted backup of this app on the server. [folder] says from which phone. */
@Serializable
internal data class NoirStoredBackup(val folder: String, val name: String, val size: Long, val at: Long)

@Serializable
internal data class NoirStoredBackups(val items: List<NoirStoredBackup>, val used: Long = 0, val limit: Long = 0)

/** [have] bytes of a backup are there. */
@Serializable
internal data class NoirBackupPart(val have: Long, val done: Boolean)

@Serializable
private data class NoirBackupName(val folder: String, val name: String)

@Serializable
private data class NoirCredentials(val username: String, val password: String)

@Serializable
private data class NoirSecretsPassword(val password: String)

@Serializable
private data class NoirAppend(val base: String?, val title: String, val append: List<NoirMessage>)

@Serializable
private data class NoirAppendResult(val count: Int)

@Serializable
private data class NoirError(
    val error: String,
    val confirm: String? = null,
    val second: NoirSecondStep? = null,
    /** The password has to be entered again. */
    val again: Boolean = false,
)

/** What the account asks for after the password. */
@Serializable
internal data class NoirSecondStep(val ticket: String, val ways: List<String> = emptyList())

@Serializable
private data class NoirSecondCode(val ticket: String, val code: String)

@Serializable
private data class NoirBrowserCode(val code: String, val verifier: String)

@Serializable
private data class NoirSignedIn(val username: String = "")

/** A command on the NOIR server that runs only after someone allows it. */
@Serializable
internal data class NoirApproval(
    val id: String,
    val tool: String,
    val user: String,
    val preview: String,
    val age: Int = 0,
    /** Seconds until the request expires. Servers before the app could approve do not send it. */
    val left: Int = (300 - age).coerceAtLeast(0),
    /** For an address that the assistant wants to open: who gets the request. */
    val site: String? = null,
    /** The address of that site if it is a device in the server's own network. */
    val inside: String? = null,
    /** For a connected service: it can also be allowed for some minutes. */
    val lasting: Boolean = false,
    /** The name of that service. */
    val service: String? = null,
) {
    val isConnector get() = tool == "connector"
    val isLink get() = tool == "web_fetch"
}

@Serializable
internal data class NoirApprovals(
    val approvals: List<NoirApproval>,
    /** This account runs commands without being asked. */
    @SerialName("allow_all") val allowAll: Boolean = false,
    /** False on a server that always asks, or that is too old for this choice. */
    @SerialName("can_allow_all") val canAllowAll: Boolean = false,
)

@Serializable
internal data class NoirPushInfo(val key: String, val registered: Boolean = false, val error: String? = null)

@Serializable
private data class NoirPushPhone(
    val endpoint: String,
    val p256dh: String,
    val auth: String,
    @SerialName("allow_host") val allowHost: String? = null,
)

/** Without [registered], [host] is a push server in the own network that the owner has to allow first. */
@Serializable
internal data class NoirPushReply(
    val registered: Boolean = false,
    val host: String? = null,
    @SerialName("can_allow") val canAllow: Boolean = false,
    val error: String? = null,
)

@Serializable
private data class NoirPushTest(val ok: Boolean, val error: String? = null)

@Serializable
private data class NoirDecision(val id: String, val action: String)

@Serializable
private data class NoirAllowAll(val on: Boolean, val action: String)

/** Waits for the reply without holding a thread. Leaving the coroutine closes the connection. */
private suspend fun Call.answer(): Response = suspendCancellableCoroutine { waiting ->
    waiting.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = waiting.resumeWithException(e)
        override fun onResponse(call: Call, response: Response) =
            waiting.resume(response) { _, unused, _ -> unused.close() }
    })
}

/** [trusted] when Android accepts the certificate for this address, as for any website. */
internal class NoirCertificate(val address: String, val encoded: ByteArray, val trusted: Boolean)

/** [confirm] names what the server wants the user to agree to before it does this. */
internal class NoirHttpException(
    val status: Int, message: String, val confirm: String? = null,
    val second: NoirSecondStep? = null, val again: Boolean = false,
) : IOException(message)

internal class NoirSyncApi private constructor(
    private val base: HttpUrl,
    private val client: OkHttpClient,
) {
    val address: String get() = base.toString()
    @Volatile private var session: Cookie? = null

    /** The signed-in session. Whoever has it can use the account, so store it only encrypted. */
    var sessionToken: String?
        get() = session?.value
        set(value) {
            session = value?.let {
                Cookie.Builder().name(sessionCookie).value(it).hostOnlyDomain(base.host).path("/").secure().httpOnly().build()
            }
        }

    /** Commands waiting for an answer. NOIR replies when they differ from [known], or after [waitSeconds]. */
    suspend fun approvals(known: Collection<String>, waitSeconds: Int): NoirApprovals =
        json.decodeFromString<NoirApprovals>(call(approvalPath, "known" to known.joinToString(","),
            client = waitingClient, wait = waitSeconds))

    suspend fun decide(id: String, approve: Boolean, always: Boolean = false, lasting: Boolean = false) {
        call(approvalPath, body = json.encodeToString(NoirDecision(id, if (always && lasting) "approve_minutes" else if (always) "approve_site" else if (approve) "approve" else "deny")),
            client = waitingClient)
    }

    suspend fun allowAll(on: Boolean) {
        call(approvalPath, body = json.encodeToString(NoirAllowAll(on, "allow_all")), client = waitingClient)
    }

    /** The key that the push provider needs to know this server. Throws HTTP 404 on an older server. */
    suspend fun pushInfo(): NoirPushInfo = json.decodeFromString<NoirPushInfo>(call("$syncPath/push", client = waitingClient))

    suspend fun registerPush(endpoint: NoirPushEndpoint, allowHost: String?): NoirPushReply = json.decodeFromString<NoirPushReply>(
        call("$syncPath/push", body = json.encodeToString(
            NoirPushPhone(endpoint.url, endpoint.key, endpoint.auth, allowHost)), client = waitingClient))

    suspend fun removePush() {
        call("$syncPath/push/remove", body = "{}", client = waitingClient)
    }

    /** Sends a message to this phone. Returns why it failed, or null. */
    suspend fun testPush(): String? = json.decodeFromString<NoirPushTest>(
        call("$syncPath/push/test", body = "{}", client = waitingClient)).let { if (it.ok) null else it.error.orEmpty() }

    /** Gives the server the fields that it does not have and returns all of them. Throws HTTP 404 on an older server. */
    suspend fun profile(new: ProfileFields): ProfileFields = json.decodeFromString<NoirProfile>(
        call("$syncPath/profile", body = json.encodeToString(NoirProfile(new)), client = waitingClient)).fields

    /** Which chats belong to the assistant: gives the server what is new and returns all. Throws HTTP 404 on an older server. */
    suspend fun kinds(new: NoirKinds): NoirKinds = json.decodeFromString(call("$syncPath/kinds", body = json.encodeToString(new), client = waitingClient))

    /** Throws HTTP 404 on an older server, and 403 when this account may not manage tasks. */
    suspend fun tasks(): NoirTaskList = json.decodeFromString(call("$syncPath/tasks", client = waitingClient))

    /** [action] is empty to save a task. */
    suspend fun task(action: String, body: JsonObject): NoirTaskReply = json.decodeFromString(
        call(listOf("$syncPath/tasks", action).filter(String::isNotEmpty).joinToString("/"),
            body = body.toString(), client = waitingClient))

    suspend fun taskModels(provider: String, search: String): List<String> = json.decodeFromString<NoirModelNames>(
        call("$syncPath/tasks/models", client = waitingClient, params = mapOf("provider" to provider, "q" to search))).models

    // A lost connection must not hide new requests for the minutes that a large transfer may take.
    private val waitingClient by lazy { client.newBuilder().readTimeout(45, TimeUnit.SECONDS).build() }

    private fun url(path: String, param: Pair<String, String>?): HttpUrl = base.newBuilder()
        .addPathSegments(path)
        .apply { if (param != null) addQueryParameter(param.first, param.second) }
        .build()

    private suspend fun call(
        path: String,
        param: Pair<String, String>? = null,
        body: String? = null,
        client: OkHttpClient = this.client,
        wait: Int? = null,
        params: Map<String, String> = emptyMap(),
    ): String =
        withContext(Dispatchers.IO) {
            val target = url(path, param).newBuilder()
                .apply {
                    if (wait != null) addQueryParameter("wait", wait.toString())
                    params.forEach(::addQueryParameter)
                }.build()
            val request = Request.Builder().url(target).apply {
                session?.takeIf { it.matches(target) }?.let { header("Cookie", "${it.name}=${it.value}") }
                if (body != null) post(body.toRequestBody(jsonType))
                header("Accept", "application/json")
                // A directly connected NOIR daemon closes its HTTP/1.0 socket after each reply.
                header("Connection", "close")
            }.build()
            client.newCall(request).answer().use { response ->
                val source = response.body.source()
                val limit = if (path.endsWith("/library")) libraryLimit else responseLimit
                if (source.request(limit + 1)) throw IOException("NOIR returned too much data.")
                val text = source.readUtf8()
                if (!response.isSuccessful) {
                    val reply = runCatching { json.decodeFromString<NoirError>(text) }.getOrNull()
                    val error = reply?.error
                    val message = when {
                        response.isRedirect -> "Use the final HTTPS URL for your NOIR server."
                        response.code == 404 && path.endsWith("/transport") -> "This NOIR server does not have mobile sync enabled."
                        path.startsWith("api/login/") && response.code == 404 -> "Update your NOIR server to use this."
                        path.startsWith("api/login/") && error != null -> error
                        response.code == 401 -> "NOIR rejected the sign-in or the session expired."
                        else -> error ?: "NOIR returned HTTP ${response.code}."
                    }
                    throw NoirHttpException(response.code, message, reply?.confirm, reply?.second, reply?.again == true)
                }
                if (path == "api/login" || path.startsWith("api/login/")) {
                    session = Cookie.parseAll(target, response.headers).firstOrNull { it.name == sessionCookie }
                        ?: throw IOException("NOIR did not return a session cookie.")
                }
                text
            }
        }

    suspend fun signIn(username: String, password: String): NoirPage {
        call("$syncPath/transport")
        call("api/login", body = json.encodeToString(NoirCredentials(username, password)))
        return list()
    }

    /** [code] comes from an authenticator app, or is a recovery code. */
    suspend fun secondStep(step: NoirSecondStep, code: String): NoirPage {
        call("api/login/second", body = json.encodeToString(NoirSecondCode(step.ticket, code)))
        return list()
    }

    /** The sign-in page of the server for the browser, which can use passkeys. */
    fun browserPage(challenge: String, state: String): String = base.newBuilder().addPathSegment("login")
        .addQueryParameter("app", challenge).addQueryParameter("state", state).build().toString()

    /** [code] came back from the browser. Only who knows the [verifier] can use it. Returns the username, too. */
    suspend fun fromBrowser(code: String, verifier: String): Pair<String, NoirPage> {
        val name = json.decodeFromString<NoirSignedIn>(call("api/login/app", body = json.encodeToString(NoirBrowserCode(code, verifier))))
        return name.username to list()
    }

    suspend fun signOut() {
        try {
            call("api/logout", body = "{}")
        } finally {
            session = null
        }
    }

    suspend fun list(after: String? = null): NoirPage =
        json.decodeFromString(call("$syncPath/conversations", after?.let { "after" to it }))

    suspend fun thread(id: String): NoirThread? = try {
        json.decodeFromString(call("$syncPath/thread", "id" to id))
    } catch (failure: NoirHttpException) {
        if (failure.status == 404) null else throw failure
    }

    suspend fun append(id: String, base: String?, title: String, messages: List<NoirMessage>): Int =
        json.decodeFromString<NoirAppendResult>(
            call("$syncPath/thread", "id" to id, json.encodeToString(NoirAppend(base, title, messages))),
        ).count

    suspend fun library(): NoirLibrarySnapshot = json.decodeFromString(call("$syncPath/library", params = mapOf("skills" to "1", "face" to "1", "harness" to "1")))

    /** [skills], [face] and [harness] as in the snapshot that the patch is for. */
    suspend fun patchLibrary(patch: NoirLibraryPatch, skills: Boolean, face: Boolean, harness: Boolean = false) {
        val flags = mapOf("skills" to skills, "face" to face, "harness" to harness).filterValues { it }.mapValues { "1" }
        call("$syncPath/library", params = flags, body = json.encodeToString(patch))
    }

    /** Throws HTTP 404 on an older server. */
    suspend fun partsOff(): NoirPartsOff = json.decodeFromString(call("$syncPath/parts"))

    suspend fun setPartsOff(parts: NoirPartsOff) {
        call("$syncPath/parts", body = json.encodeToString(parts))
    }

    /** Throws HTTP 404 on an older server. */
    suspend fun faceFile(kind: FaceKind): NoirStoredFile = json.decodeFromString(call("$syncPath/face/${kind.key}"))

    suspend fun removeFaceFile(kind: FaceKind) {
        call("$syncPath/face/${kind.key}", "gone" to "1", "{}")
    }

    suspend fun sendFaceFile(kind: FaceKind, bytes: ByteArray, sha256: String): Unit = withContext(Dispatchers.IO) {
        val request = archiveRequest(url("$syncPath/face/${kind.key}", null)).header("X-Noir-Sha256", sha256).post(bytes.toRequestBody(binaryType)).build()
        client.newCall(request).answer().use(::archiveError)
    }

    suspend fun fetchFaceFile(kind: FaceKind): ByteArray = withContext(Dispatchers.IO) {
        client.newCall(archiveRequest(url("$syncPath/face/${kind.key}", "file" to "1")).build()).answer().use { response ->
            archiveError(response)
            val body = response.body.source()
            if (body.request(FACE_FILE_BYTES + 1)) throw IOException("NOIR returned too much data.")
            body.readByteArray()
        }
    }

    suspend fun secrets(): NoirSecretsReply = json.decodeFromString(call("$syncPath/secrets"))

    suspend fun patchSecrets(patch: NoirSecretsPatch): NoirSecretsResult =
        json.decodeFromString(call("$syncPath/secrets", body = json.encodeToString(patch)))

    /** Only this sign-in may read the keys from now on. */
    suspend fun allowSecrets(password: String) {
        try {
            call("$syncPath/secrets/allow", body = json.encodeToString(NoirSecretsPassword(password)))
        } catch (failure: NoirHttpException) {
            if (failure.status != 404) throw failure
            throw NoirHttpException(404, "Update your NOIR server to sync API keys.")
        }
    }

    suspend fun stopSecrets() {
        call("$syncPath/secrets/stop", body = "{}")
    }

    suspend fun archiveState(id: String): NoirArchiveRevision? = withContext(Dispatchers.IO) {
        val target = url("$syncPath/archive", "id" to id).newBuilder()
            .addQueryParameter("peek", "1").build()
        client.newCall(archiveRequest(target).build()).answer().use { response ->
            if (response.code == 404) return@withContext null
            archiveError(response)
            json.decodeFromString<NoirArchiveRevision>(response.body.string())
        }
    }

    /** The current chat on NOIR. With [native], branches that only exist in older syncs are left out. */
    suspend fun manifest(id: String, native: Boolean): Pair<String, NoirManifest> = withContext(Dispatchers.IO) {
        val target = url("$syncPath/archive", "id" to id).newBuilder()
            .apply { if (native) addQueryParameter("native", "1") }.build()
        client.newCall(archiveRequest(target).build()).answer().use { response ->
            archiveError(response)
            val revision = response.header("ETag")?.trim('"')
                ?: throw IOException("NOIR did not supply an archive revision.")
            revision to json.decodeFromString<NoirManifest>(response.body.string())
        }
    }

    /**
     * Saves the chat described by [manifest]. NOIR merges its own changes since [baseRevision]
     * when they do not conflict, and answers with HTTP 412 when they do.
     */
    suspend fun commit(id: String, baseRevision: String?, operation: String, manifest: NoirManifest) =
        withContext(Dispatchers.IO) {
            val target = url("$syncPath/archive", "id" to id)
            val request = archiveRequest(target).header("X-Noir-Sync-Base", baseRevision ?: "new")
                .header("X-Noir-Sync-Operation", operation)
                .post(json.encodeToString(manifest).toRequestBody(jsonType)).build()
            client.newCall(request).answer().use { response ->
                archiveError(response)
                json.decodeFromString<NoirArchiveRevision>(response.body.string())
            }
        }

    /** Returns the pieces that NOIR does not have yet. */
    suspend fun missingPieces(hashes: Collection<String>): Set<String> = hashes.chunked(planBatch).flatMapTo(mutableSetOf()) {
        val reply = pieceCall("plan", json.encodeToString(NoirPieceNames(it)).toRequestBody(jsonType))
        json.decodeFromString<NoirMissing>(reply.decodeToString()).missing
    }

    suspend fun storePieces(frames: ByteArray) {
        pieceCall("store", frames.toRequestBody(binaryType))
    }

    suspend fun fetchPieces(hashes: List<String>): ByteArray =
        pieceCall("fetch", json.encodeToString(NoirPieceNames(hashes)).toRequestBody(jsonType))

    /** Repeating a piece request is harmless, so a dropped connection is retried. */
    private suspend fun pieceCall(action: String, body: okhttp3.RequestBody): ByteArray = withContext(Dispatchers.IO) {
        var attempt = 0
        while (true) {
            try {
                val request = archiveRequest(url("$syncPath/pieces/$action", null)).post(body).build()
                return@withContext client.newCall(request).answer().use { response ->
                    archiveError(response)
                    response.body.bytes()
                }
            } catch (failure: IOException) {
                if (failure is NoirHttpException || ++attempt == 3) throw failure
                kotlinx.coroutines.delay(attempt * 1000L)
            }
        }
        @Suppress("UNREACHABLE_CODE")
        error("unreachable")
    }

    /** Throws HTTP 404 on an older server. */
    suspend fun backups(): NoirStoredBackups = json.decodeFromString(call("$syncPath/backups", client = waitingClient))

    suspend fun deleteBackup(folder: String, name: String): NoirStoredBackups = json.decodeFromString(
        call("$syncPath/backups/delete", body = json.encodeToString(NoirBackupName(folder, name)), client = waitingClient))

    /** Adds [bytes], which begin at [at]. Without any, it only asks how much is there. The server keeps the newest [keep]. */
    suspend fun backupPiece(folder: String, name: String, size: Long, at: Long, keep: Int, bytes: ByteArray): NoirBackupPart =
        withContext(Dispatchers.IO) {
            val target = backupUrl("piece", folder, name).addQueryParameter("size", "$size").addQueryParameter("at", "$at")
                .addQueryParameter("keep", "$keep").build()
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            client.newCall(archiveRequest(target).header("X-Noir-Sha256", hash).post(bytes.toRequestBody(binaryType)).build()).answer().use { response ->
                archiveError(response)
                json.decodeFromString<NoirBackupPart>(response.body.string())
            }
        }

    /** Adds to [file] what it does not have yet. */
    suspend fun fetchBackup(folder: String, name: String, file: java.io.File, told: (Long) -> Unit) = withContext(Dispatchers.IO) {
        val target = backupUrl("file", folder, name).addQueryParameter("from", "${file.length()}").build()
        client.newCall(archiveRequest(target).build()).answer().use { response ->
            archiveError(response)
            java.io.FileOutputStream(file, true).use { out ->
                val source = response.body.byteStream()
                val buffer = ByteArray(256 * 1024)
                var have = file.length()
                while (true) {
                    ensureActive()
                    val read = source.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    have += read
                    told(have)
                }
            }
        }
    }

    /** Throws HTTP 404 on an older server and 403 while its sandbox is off. */
    suspend fun sandboxFiles(): NoirSandboxListing = withContext(Dispatchers.IO) {
        waitingClient.newCall(archiveRequest(url("$syncPath/sandbox", null)).build()).answer().use { response ->
            archiveError(response)
            val body = response.body.source()
            if (body.request(SANDBOX_LIST_BYTES + 1)) throw IOException("NOIR returned too much data.")
            json.decodeFromString<NoirSandboxAnswer>(body.readUtf8()).listing()
        }
    }

    suspend fun sandboxFile(path: String): ByteArray = withContext(Dispatchers.IO) {
        client.newCall(archiveRequest(url("$syncPath/sandbox/file", "path" to path)).build()).answer().use { response ->
            archiveError(response)
            val body = response.body.source()
            if (body.request(SandboxFilesSync.MAX_BYTES + 1)) throw IOException("NOIR returned too much data.")
            body.readByteArray()
        }
    }

    suspend fun putSandboxFile(path: String, bytes: ByteArray, file: SandboxFile, base: String) = sandboxChange("file", path, base, bytes) {
        addQueryParameter("at", "${file.at.coerceIn(0, 99_999_999_999_999)}")
        if (file.run) addQueryParameter("run", "1")
    }

    suspend fun deleteSandboxFile(path: String, base: String) = sandboxChange("delete", path, base, ByteArray(0)) {}

    private suspend fun sandboxChange(action: String, path: String, base: String, bytes: ByteArray, more: HttpUrl.Builder.() -> Unit) = withContext(Dispatchers.IO) {
        val target = url("$syncPath/sandbox/$action", "path" to path).newBuilder().addQueryParameter("base", base).apply(more).build()
        client.newCall(archiveRequest(target).header("X-Noir-Sha256", SandboxFilesSync.hash(bytes)).post(bytes.toRequestBody(binaryType)).build())
            .answer().use(::archiveError)
    }

    private fun backupUrl(action: String, folder: String, name: String): HttpUrl.Builder =
        url("$syncPath/backups/$action", "folder" to folder).newBuilder().addQueryParameter("name", name)

    private fun archiveRequest(target: HttpUrl): Request.Builder = Request.Builder().url(target).apply {
        session?.takeIf { it.matches(target) }?.let { header("Cookie", "${it.name}=${it.value}") }
        header("Connection", "close")
    }

    private fun archiveError(response: okhttp3.Response) {
        if (response.isSuccessful) return
        val error = runCatching {
            json.decodeFromString<NoirError>(response.peekBody(8192).string()).error
        }.getOrNull()
        throw NoirHttpException(response.code, error ?: "NOIR returned HTTP ${response.code}.")
    }

    companion object {
        private const val sessionCookie = "cairn-session"
        private const val approvalPath = "api/cmd-approvals"
        private const val FACE_FILE_BYTES = 24L * 1024 * 1024
        private const val syncPath = "api/mobile-sync/v1"
        private const val responseLimit = 7L * 1024 * 1024
        private const val libraryLimit = 24L * 1024 * 1024
        private const val planBatch = 50_000
        private val binaryType = "application/octet-stream".toMediaType()
        private val jsonType = "application/json; charset=utf-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }
        private val defaults = OkHttpClient.Builder()
            .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            // Pieces keep each transfer small. NOIR may need minutes to save a very long chat.
            .writeTimeout(60, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.MINUTES)
            .build()

        /**
         * Looks at the server's certificate without signing in. Nothing is sent to a server that Android does not
         * trust: compare [fingerprint] with the one on the website first.
         */
        suspend fun certificateOf(address: String, android: OkHttpClient = defaults): NoirCertificate {
            val url = checkedAddress(address)
            fun found(certificate: X509Certificate, trusted: Boolean) =
                NoirCertificate(withSlash(url).toString(), certificate.encoded, trusted)
            val seen = AtomicReference<X509Certificate>()
            @SuppressLint("CustomX509TrustManager")
            val look = object : X509TrustManager {
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                    seen.set(chain.first())
                    throw CertificateException("Not confirmed yet")
                }
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException()
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            suspend fun OkHttpClient.visit() = newCall(Request.Builder().url(url).head().build()).answer()
                .use { it.handshake?.peerCertificates?.firstOrNull() as? X509Certificate }
            try {
                return found(checkNotNull(android.visit()) { "The server did not send a certificate." }, trusted = true)
            } catch (_: SSLException) {
                // Not trusted. The next connection only looks at the certificate and always fails.
            }
            val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(look), null) }
            try {
                defaults.newBuilder().sslSocketFactory(tls.socketFactory, look).build().visit()
            } catch (failure: IOException) {
                if (seen.get() == null) throw failure
            }
            return found(checkNotNull(seen.get()) { "The server did not send a certificate." }, trusted = false)
        }

        private fun withSlash(url: HttpUrl): HttpUrl =
            if (url.encodedPath.endsWith('/')) url else url.newBuilder().addPathSegment("").build()

        /** The SHA-256 fingerprint in groups of four, as the website shows it. */
        fun fingerprint(certificate: ByteArray): String {
            val encoded = CertificateFactory.getInstance("X.509").generateCertificate(certificate.inputStream()).encoded
            return MessageDigest.getInstance("SHA-256").digest(encoded).joinToString("") { "%02X".format(it) }
                .chunked(4).joinToString(" ")
        }

        private fun checkedAddress(address: String): HttpUrl {
            val typed = address.trim()
            val url = (if ("://" in typed) typed else "https://$typed").toHttpUrlOrNull()
            require(url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty() &&
                url.query == null && url.fragment == null) { "Enter a NOIR HTTPS URL, including its path prefix if used." }
            return url
        }

        /**
         * With [serverCertificate], only that certificate is accepted. Without it, Android decides as for any website,
         * so a public certificate may be renewed at any time.
         */
        fun connect(address: String, serverCertificate: ByteArray?): NoirSyncApi {
            val url = checkedAddress(address)
            val normalized = withSlash(url)
            if (serverCertificate == null) return NoirSyncApi(normalized, defaults)
            return NoirSyncApi(normalized, pinned(defaults, normalized.host, serverCertificate))
        }

        /** A copy of [client] that accepts only [encoded], a certificate that the user confirmed. */
        fun pinned(client: OkHttpClient, host: String, encoded: ByteArray): OkHttpClient {
            val certificate = CertificateFactory.getInstance("X.509")
                .generateCertificate(encoded.inputStream()) as X509Certificate
            certificate.checkValidity()

            val roots = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, null)
                setCertificateEntry("noir-daemon", certificate)
            }
            val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
                init(roots)
            }
            val trust = factory.trustManagers.filterIsInstance<X509TrustManager>().single()
            val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
            val pin = CertificatePinner.Builder()
                .add(host, CertificatePinner.pin(certificate))
                .build()
            return client.newBuilder().sslSocketFactory(tls.socketFactory, trust)
                .certificatePinner(pin)
                // Only this one certificate is accepted, so it does not matter which name or IP address it was made for.
                .hostnameVerifier { _, session -> session.peerCertificates.firstOrNull() == certificate }
                .build()
        }
    }
}
