package com.newoether.agora.connectors

import com.newoether.agora.auth.CallbackReply
import com.newoether.agora.auth.LoopbackCallbackServer
import com.newoether.agora.auth.Pkce
import com.newoether.agora.connectors.ConnectorException.Kind
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** [lifetime] is in seconds. [refresh] is null if the service keeps the one it gave before. */
internal class ConnectorTokens(val access: String, val refresh: String?, val lifetime: Long)

/**
 * Browser sign-in at Google and Microsoft with the user's own app registration, for reading only unless they chose more.
 * Google sends the browser back to a port on this phone, which its "Desktop app" clients allow.
 * Microsoft shows a page where the user enters a code.
 */
internal class ConnectorSignIn(
    private val http: ConnectorHttp,
    private val openBrowser: (String) -> Unit,
    private val google: GoogleHosts = GoogleHosts(),
    /** "TENANT" stands for the kind of accounts. A registration for personal accounts only is refused at "common". */
    private val microsoft: String = "https://login.microsoftonline.com/TENANT/oauth2/v2.0/",
) {
    class GoogleHosts(
        val consent: String = "https://accounts.google.com/o/oauth2/v2/auth",
        val token: String = "https://oauth2.googleapis.com/token",
        val revoke: String = "https://oauth2.googleapis.com/revoke",
    )

    suspend fun google(entry: ConnectorEntry, doneTitle: String, doneText: String): ConnectorTokens {
        val verifier = Pkce.randomToken(48)
        val state = Pkce.randomToken()
        return LoopbackCallbackServer.open(0).use { server ->
            val back = "http://127.0.0.1:${server.port}$CALLBACK"
            openBrowser(
                google.consent.toHttpUrl().newBuilder()
                    .addQueryParameter("client_id", entry.user)
                    .addQueryParameter("redirect_uri", back)
                    .addQueryParameter("response_type", "code")
                    .addQueryParameter("scope", googleScopes(entry))
                    // Without these two, Google gives no lasting access.
                    .addQueryParameter("access_type", "offline")
                    .addQueryParameter("prompt", "consent")
                    .addQueryParameter("state", state)
                    .addQueryParameter("code_challenge", Pkce.challenge(verifier))
                    .addQueryParameter("code_challenge_method", "S256")
                    .build().toString(),
            )
            withTimeout(SIGN_IN_MS) {
                server.await(CALLBACK) { answer ->
                    val result = runCatching {
                        if (answer["state"] != state) throw refused("Google", "the answer belongs to another sign-in")
                        val code = answer["code"]?.takeIf(String::isNotBlank)
                            ?: throw refused("Google", answer["error"]?.take(60) ?: "no code")
                        val form = FormBody.Builder().add("grant_type", "authorization_code").add("code", code)
                            .add("redirect_uri", back).add("code_verifier", verifier)
                        tokens("Google", post("Google", google.token, form.client(entry)), needsRefresh = true)
                    }
                    result to CallbackReply.Page(doneTitle, result.exceptionOrNull()?.message ?: doneText)
                }
            }.getOrThrow()
        }
    }

    suspend fun microsoft(entry: ConnectorEntry, showCode: (String) -> Unit): ConnectorTokens {
        val start = post(
            MICROSOFT, address(entry) + "devicecode",
            FormBody.Builder().add("client_id", entry.user).add("scope", microsoftScopes(entry.scope)),
        )
        val device = start["device_code"].text
        val code = start["user_code"].text
        if (device == null || code == null) throw refused(MICROSOFT, start["error"].text?.take(60) ?: "no code")
        val page = start["verification_uri"].text?.toHttpUrlOrNull()
            ?.takeIf { it.isHttps && (it.host == "microsoft.com" || it.host.endsWith(".microsoft.com")) }
            ?: "https://microsoft.com/devicelogin".toHttpUrl()
        var pause = (start["interval"].text?.toLongOrNull() ?: 5L).coerceIn(1, 60)
        showCode(code)
        openBrowser(page.toString())
        return withTimeout((start["expires_in"].text?.toLongOrNull() ?: 900L).coerceIn(60, 900) * 1000) {
            while (true) {
                delay(pause * 1000)
                val answer = try {
                    post(
                        MICROSOFT, address(entry) + "token",
                        FormBody.Builder().add("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
                            .add("client_id", entry.user).add("device_code", device),
                    )
                } catch (offline: ConnectorException) {
                    // Android may cut the connection while the browser is in front.
                    if (offline.kind == Kind.UNREACHABLE) continue
                    throw offline
                }
                when (answer["error"].text) {
                    "authorization_pending" -> continue
                    "slow_down" -> pause += 5
                    else -> return@withTimeout tokens(MICROSOFT, answer, needsRefresh = true)
                }
            }
            @Suppress("UNREACHABLE_CODE") error("unreachable")
        }
    }

    suspend fun refresh(entry: ConnectorEntry): ConnectorTokens {
        val form = FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", entry.refresh)
        return if (entry.service in GOOGLE) {
            tokens("Google", post("Google", google.token, form.client(entry)), needsRefresh = false)
        } else {
            form.add("client_id", entry.user).add("scope", microsoftScopes(entry.scope))
            tokens(MICROSOFT, post(MICROSOFT, address(entry) + "token", form), needsRefresh = false)
        }
    }

    /** Ends the access at Google. Microsoft offers this only on its website. */
    suspend fun revoke(entry: ConnectorEntry) {
        if (entry.service !in GOOGLE || entry.refresh.isEmpty()) return
        http.send("Google", google.revoke.toHttpUrl(), method = "POST", body = FormBody.Builder().add("token", entry.refresh).build())
    }

    private fun address(entry: ConnectorEntry) = microsoft.replace("TENANT", if (entry.service == "outlook") "consumers" else "common")

    private fun FormBody.Builder.client(entry: ConnectorEntry) = apply {
        add("client_id", entry.user)
        if (entry.secret.isNotEmpty()) add("client_secret", entry.secret)
    }

    private suspend fun post(service: String, address: String, form: FormBody.Builder): JsonElement? {
        val reply = http.send(service, address.toHttpUrl(), method = "POST", body = form.build(), repeatable = false)
        if (reply.status >= 500) throw ConnectorException(Kind.UNREACHABLE, "Error: $service answered HTTP ${reply.status}.")
        return reply.json()
    }

    private fun tokens(service: String, answer: JsonElement?, needsRefresh: Boolean): ConnectorTokens {
        val access = answer["access_token"].text
        val refresh = answer["refresh_token"].text
        if (access == null || needsRefresh && refresh == null) {
            throw refused(service, answer["error"].text?.take(60) ?: "no token")
        }
        return ConnectorTokens(access, refresh, answer["expires_in"].text?.toLongOrNull() ?: 3600)
    }

    private fun refused(service: String, why: String) =
        ConnectorException(Kind.REFUSED, "Error: $service refused the sign-in ($why). The user can connect it again in the settings.")

    private companion object {
        const val CALLBACK = "/callback"
        const val SIGN_IN_MS = 10 * 60_000L
        const val MICROSOFT = "Microsoft"
        const val GOOGLE_API = "https://www.googleapis.com/auth/"

        val GOOGLE = setOf("google", "gmail")

        /** The connection "gmail" is for mail alone and asks for nothing else. */
        fun googleScopes(entry: ConnectorEntry) =
            (if (entry.scope == "read") listOf("gmail.readonly", "calendar.readonly", "drive.readonly")
            else listOf("gmail.modify", "gmail.settings.basic", "calendar", "drive", "documents", "spreadsheets", "presentations", "tasks", "contacts"))
                .filter { entry.service != "gmail" || it.startsWith("gmail.") }
                .joinToString(" ") { GOOGLE_API + it }

        /** Teams is only for work and school accounts; a private account cannot sign in with its rights. */
        fun microsoftScopes(scope: String) = when (scope) {
            "read" -> "User.Read offline_access Mail.Read Calendars.Read Files.Read.All"
            else -> "User.Read offline_access Mail.ReadWrite Mail.Send MailboxSettings.ReadWrite Calendars.ReadWrite " +
                "Files.ReadWrite.All Tasks.ReadWrite Contacts.ReadWrite Notes.ReadWrite" +
                if (scope == "work") " Chat.ReadWrite Team.ReadBasic.All Channel.ReadBasic.All ChannelMessage.Send" else ""
        }
    }
}
