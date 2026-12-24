package com.newoether.agora.connectors

import android.util.Xml
import androidx.core.text.HtmlCompat
import com.newoether.agora.connectors.ConnectorException.Kind
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException

/** Reads from the connected services. The names and results are those of the NOIR server. */
internal class ConnectorTools(
    private val connectors: Connectors,
    private val http: ConnectorHttp,
    private val hosts: Hosts = Hosts(),
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    class Hosts(
        val github: String = "https://api.github.com",
        val google: String = "https://www.googleapis.com",
        val gmail: String = "https://gmail.googleapis.com",
        val microsoft: String = "https://graph.microsoft.com",
    )

    suspend fun run(name: String, args: JsonObject): String = when (name) {
        "github_repos" -> githubRepos(args.count("max", 30, 50))
        "github_notifications" -> githubNotifications(args.count("max", 30, 50))
        "github_runs" -> githubRuns(args.word("owner"), args.word("repo"))
        "gmail_search" -> gmailSearch(args.needed("query"), args.count("max", 5, 20))
        "gmail_read" -> gmailRead(args.needed("id"))
        "calendar_today" -> googleCalendar()
        "drive_list" -> drive(args["query"].text.orEmpty().trim())
        "outlook_search" -> outlookSearch(args.needed("query"), args.count("max", 5, 20))
        "outlook_read" -> outlookRead(args.needed("id"))
        "ms_calendar_today" -> microsoftCalendar()
        "onedrive_list" -> oneDrive(args["query"].text.orEmpty().trim())
        "ha_states" -> homeStates(args["filter"].text.orEmpty().trim())
        "ha_state" -> homeState(args.needed("entity_id"))
        "nextcloud_list" -> nextcloudList(args["path"].text.orEmpty())
        "nextcloud_read" -> nextcloudRead(args.needed("path"))
        "opnsense_status" -> firewallStatus(open(Connector.OPNSENSE))
        "opnsense_services" -> firewallServices()
        else -> throw ConnectorException(Kind.OTHER, "Error: unknown tool $name.")
    }

    /** Proves that [entry] works and returns whom or what it belongs to. */
    suspend fun check(connector: Connector, entry: ConnectorEntry, token: String?): String = when (connector) {
        Connector.GITHUB -> github(entry, "user")["login"].text.orEmpty()
        // The user may have allowed the calendar but not the mail. Then there is no name to show.
        Connector.GOOGLE -> try {
            get("Google", hosts.gmail, "gmail/v1/users/me/profile", bearer(token.orEmpty()))["emailAddress"].text.orEmpty()
        } catch (refused: ConnectorException) {
            if (refused.kind == Kind.REFUSED) "" else throw refused
        }
        Connector.MICROSOFT -> get("Microsoft", hosts.microsoft, "v1.0/me", bearer(token.orEmpty())).let {
            it["mail"].text ?: it["userPrincipalName"].text.orEmpty()
        }
        Connector.HOME_ASSISTANT -> home(entry, "api/config").let {
            listOfNotNull(it["location_name"].text, it["version"].text).joinToString(" ")
        }
        Connector.NEXTCLOUD -> { dav(entry, emptyList(), "PROPFIND", depth = "0"); entry.user }
        Connector.OPNSENSE -> firewallStatus(entry).lineSequence().first().removePrefix("OPNsense: ")
    }

    // GitHub

    private suspend fun github(entry: ConnectorEntry, path: String, vararg query: Pair<String, String>): JsonElement? =
        get("GitHub", hosts.github, path, bearer(entry.secret) + mapOf(
            "Accept" to "application/vnd.github+json", "X-GitHub-Api-Version" to "2022-11-28",
        ), *query)

    private suspend fun githubRepos(max: Int): String {
        val rows = github(open(Connector.GITHUB), "user/repos", "per_page" to "$max", "sort" to "updated",
            "affiliation" to "owner,collaborator,organization_member").items
        if (rows.isEmpty()) return "GitHub: this token sees no repositories."
        return "GitHub repositories, most recently updated first (${rows.size} shown):" + rows.lines { repo ->
            listOfNotNull(
                "${repo["full_name"].text} [${if (repo["private"].text == "true") "private" else "public"}]",
                repo["language"].text, "pushed ${repo["pushed_at"].text?.take(10)}",
                repo["description"].text?.take(100),
            ).joinToString(" | ")
        }
    }

    private suspend fun githubNotifications(max: Int): String {
        val rows = github(open(Connector.GITHUB), "notifications", "per_page" to "$max").items
        if (rows.isEmpty()) return "GitHub: no unread notifications."
        return "GitHub notifications (${rows.size} shown):" + rows.lines {
            "${it["updated_at"].text?.take(16)} | ${it["reason"].text} | ${it["subject"]["title"].text?.take(120)} | ${it["repository"]["full_name"].text}"
        }
    }

    private suspend fun githubRuns(owner: String, repo: String): String {
        val rows = github(open(Connector.GITHUB), "repos/$owner/$repo/actions/runs", "per_page" to "10")["workflow_runs"].items
        if (rows.isEmpty()) return "GitHub Actions: no runs in $owner/$repo."
        return "GitHub Actions runs of $owner/$repo, newest first:" + rows.lines {
            "#${it["run_number"].text} ${it["name"].text} | ${it["head_branch"].text} | " +
                "${it["conclusion"].text ?: it["status"].text} | ${it["updated_at"].text?.take(16)}"
        }
    }

    // Google

    private suspend fun google(host: String, path: String, vararg query: Pair<String, String>): JsonElement? =
        withToken(Connector.GOOGLE) { get("Google", host, path, bearer(it), *query) }

    private suspend fun gmailSearch(query: String, max: Int): String = coroutineScope {
        val found = google(hosts.gmail, "gmail/v1/users/me/messages", "q" to query, "maxResults" to "$max")["messages"].items
            .mapNotNull { it["id"].text }
        if (found.isEmpty()) return@coroutineScope "Gmail: no messages match \"$query\"."
        val mails = found.map { id ->
            async {
                id to google(hosts.gmail, "gmail/v1/users/me/messages/$id", "format" to "metadata",
                    "metadataHeaders" to "From", "metadataHeaders" to "Subject", "metadataHeaders" to "Date")
            }
        }.awaitAll()
        "Gmail results for \"$query\" (${mails.size} shown):" + mails.lines { (id, mail) ->
            "[$id] ${mail.header("Date")} | from: ${mail.header("From")} | ${mail.header("Subject")}"
        }
    }

    private suspend fun gmailRead(id: String): String {
        if (!id.matches(Regex("[A-Za-z0-9_-]{4,128}"))) throw wrong("gmail_read needs an id from gmail_search")
        val mail = google(hosts.gmail, "gmail/v1/users/me/messages/$id", "format" to "full")
        val parts = mutableListOf<Pair<String, String>>()
        fun walk(part: JsonElement?) {
            part["body"]["data"].text?.let { parts += part["mimeType"].text.orEmpty() to it }
            part["parts"].items.forEach(::walk)
        }
        walk(mail["payload"])
        fun decode(data: String) = Base64.getUrlDecoder().decode(data.trimEnd('=')).toString(Charsets.UTF_8)
        val body = parts.find { it.first == "text/plain" }?.let { decode(it.second) }
            ?: parts.find { it.first == "text/html" }?.let { readable(decode(it.second)) }
            ?: "(This message has no text.)"
        return "Gmail message $id | from: ${mail.header("From")} | to: ${mail.header("To")} | date: ${mail.header("Date")} | " +
            "subject: ${mail.header("Subject")}\n---\n" + body.limited()
    }

    private fun JsonElement?.header(name: String) =
        this["payload"]["headers"].items.find { it["name"].text.equals(name, ignoreCase = true) }["value"].text ?: "?"

    private suspend fun googleCalendar(): String {
        val (from, until) = today()
        val events = google(hosts.google, "calendar/v3/calendars/primary/events", "timeMin" to from.iso(), "timeMax" to until.iso(),
            "singleEvents" to "true", "orderBy" to "startTime", "maxResults" to "100")["items"].items
            .filter { it["status"].text != "cancelled" }
        if (events.isEmpty()) return "Calendar: nothing today, ${from.toLocalDate()}."
        fun JsonElement?.at() = this["dateTime"].text?.take(16) ?: this["date"].text ?: "?"
        return "Calendar today, ${from.toLocalDate()}:" + events.lines {
            "${it["start"].at()} -> ${it["end"].at()} | ${it["summary"].text ?: "(no title)"}" +
                it["location"].text?.let { place -> " | $place" }.orEmpty()
        }
    }

    private suspend fun drive(query: String): String {
        val name = query.replace(Regex("['\\\\\\n]"), " ").trim()
        val conditions = listOfNotNull("trashed = false", name.takeIf(String::isNotEmpty)?.let { "name contains '$it'" })
        val files = google(hosts.google, "drive/v3/files", "q" to conditions.joinToString(" and "), "pageSize" to "100",
            "fields" to "files(id,name,mimeType,size,modifiedTime)", "orderBy" to "modifiedTime desc")["files"].items
        if (files.isEmpty()) return "Drive: no files found."
        return "Drive (${files.size} files, most recently changed first):" + files.lines {
            val folder = if (it["mimeType"].text == "application/vnd.google-apps.folder") "/" else ""
            "${it["name"].text}$folder (${it["size"].text ?: "-"} bytes, ${it["modifiedTime"].text?.take(16)})"
        }
    }

    // Microsoft 365

    private suspend fun microsoft(path: String, vararg query: Pair<String, String>, headers: Map<String, String> = emptyMap()): JsonElement? =
        withToken(Connector.MICROSOFT) { get("Microsoft", hosts.microsoft, "v1.0/me/$path", bearer(it) + headers, *query) }

    private suspend fun outlookSearch(query: String, max: Int): String {
        // Microsoft sorts a search by date itself and refuses to be asked for it.
        val mails = microsoft("messages", "\$search" to "\"${query.replace('"', '\'')}\"", "\$top" to "$max",
            "\$select" to "id,subject,from,receivedDateTime")["value"].items
        if (mails.isEmpty()) return "Outlook: no messages match \"$query\"."
        return "Outlook results for \"$query\" (${mails.size} shown):" + mails.lines {
            "[${it["id"].text}] ${it["receivedDateTime"].text?.take(16)} | from: ${it["from"]["emailAddress"]["address"].text} | " +
                (it["subject"].text ?: "(no subject)")
        }
    }

    private suspend fun outlookRead(id: String): String {
        if (!id.matches(Regex("[A-Za-z0-9._\\-+=/]{8,400}"))) throw wrong("outlook_read needs an id from outlook_search")
        val mail = withToken(Connector.MICROSOFT) { token ->
            val url = hosts.microsoft.toHttpUrl().newBuilder().addPathSegments("v1.0/me/messages").addPathSegment(id)
                .addQueryParameter("\$select", "subject,from,toRecipients,receivedDateTime,body").build()
            get("Microsoft", url, bearer(token))
        }
        val text = mail["body"]["content"].text.orEmpty()
        val to = mail["toRecipients"].items.mapNotNull { it["emailAddress"]["address"].text }.joinToString(", ")
        return "Outlook message | from: ${mail["from"]["emailAddress"]["address"].text} | to: $to | " +
            "date: ${mail["receivedDateTime"].text?.take(16)} | subject: ${mail["subject"].text}\n---\n" +
            (if (mail["body"]["contentType"].text.equals("html", ignoreCase = true)) readable(text) else text).limited()
    }

    private suspend fun microsoftCalendar(): String {
        val (from, until) = today()
        val events = microsoft("calendarView", "startDateTime" to from.iso(), "endDateTime" to until.iso(),
            "\$select" to "subject,start,end,isCancelled,location", "\$orderby" to "start/dateTime", "\$top" to "100",
            headers = mapOf("Prefer" to "outlook.timezone=\"${zone().id}\""))["value"].items
            .filter { it["isCancelled"].text != "true" }
        if (events.isEmpty()) return "Calendar: nothing today, ${from.toLocalDate()}."
        return "Calendar today, ${from.toLocalDate()}:" + events.lines {
            "${it["start"]["dateTime"].text?.take(16)} -> ${it["end"]["dateTime"].text?.take(16)} | ${it["subject"].text ?: "(no title)"}" +
                it["location"]["displayName"].text?.takeIf(String::isNotBlank)?.let { place -> " | $place" }.orEmpty()
        }
    }

    private suspend fun oneDrive(query: String): String {
        val files = microsoft("drive/root/children", "\$select" to "name,folder,size,lastModifiedDateTime", "\$top" to "200")["value"].items
            .filter { query.isEmpty() || it["name"].text.orEmpty().contains(query, ignoreCase = true) }
        if (files.isEmpty()) return "OneDrive: nothing found in the main folder."
        return "OneDrive main folder (${files.size} items):" + files.lines {
            "${it["name"].text}${if (it["folder"] != null) "/" else ""} (${it["size"].text ?: "-"} bytes, ${it["lastModifiedDateTime"].text?.take(16)})"
        }
    }

    // Home Assistant

    private suspend fun home(entry: ConnectorEntry, path: String): JsonElement? {
        val url = entry.address.toHttpUrl().newBuilder().addPathSegments(path).build()
        return get("Home Assistant", url, bearer(entry.secret), entry.certificate)
    }

    private suspend fun homeStates(filter: String): String {
        val all = home(open(Connector.HOME_ASSISTANT), "api/states").items
        val found = all.filter {
            filter.isEmpty() || it["entity_id"].text.orEmpty().contains(filter, ignoreCase = true) ||
                it["attributes"]["friendly_name"].text.orEmpty().contains(filter, ignoreCase = true)
        }
        if (found.isEmpty()) return "Home Assistant: nothing matches \"$filter\"."
        return "Home Assistant (${found.size} of ${all.size} entities):" + found.take(ROWS).lines {
            "${it["entity_id"].text} = ${it["state"].text}" + it["attributes"]["friendly_name"].text?.let { name -> " ($name)" }.orEmpty()
        } + if (found.size > ROWS) "\n  ... ${found.size - ROWS} more. Use filter, for example \"light.\"." else ""
    }

    private suspend fun homeState(id: String): String {
        if (!id.matches(Regex("[A-Za-z0-9_]+\\.[A-Za-z0-9_]+"))) throw wrong("ha_state needs an entity_id like light.kitchen")
        val state = home(open(Connector.HOME_ASSISTANT), "api/states/$id")
        return "$id = ${state["state"].text}\n  last changed: ${state["last_changed"].text}" +
            (state["attributes"] as? JsonObject).orEmpty().entries.sortedBy { it.key }.take(30).lines { (name, value) ->
                "$name: ${(value.text ?: value.toString()).take(200)}"
            }
    }

    // Nextcloud

    private suspend fun dav(entry: ConnectorEntry, path: List<String>, method: String, depth: String? = null): ConnectorReply {
        val url = entry.address.toHttpUrl().newBuilder().addPathSegments("remote.php/dav/files").addPathSegment(entry.user)
            .apply { path.forEach(::addPathSegment) }.build()
        val body = if (method == "PROPFIND") PROPERTIES.toRequestBody("application/xml".toMediaType()) else null
        val headers = mapOf("Authorization" to ConnectorHttp.basic(entry.user, entry.secret), "OCS-APIRequest" to "true") +
            depth?.let { mapOf("Depth" to it) }.orEmpty()
        return http.send("Nextcloud", url, headers, method, body, entry.certificate).also { verify("Nextcloud", it) }
    }

    private suspend fun nextcloudList(typed: String): String {
        val path = folders(typed)
        val shown = "/" + path.joinToString("/")
        val rows = files(dav(open(Connector.NEXTCLOUD), path, "PROPFIND", depth = "1").text).drop(1)
        if (rows.isEmpty()) return "Nextcloud $shown is empty."
        return "Nextcloud $shown (${rows.size} entries):" + rows.take(ROWS).lines { it } +
            if (rows.size > ROWS) "\n  ... ${rows.size - ROWS} more. List a folder inside it." else ""
    }

    private suspend fun nextcloudRead(typed: String): String {
        val path = folders(typed).ifEmpty { throw wrong("nextcloud_read needs the path of a file") }
        val body = dav(open(Connector.NEXTCLOUD), path, "GET").body
        val head = "Nextcloud /${path.joinToString("/")} (${body.size} bytes)"
        if (body.take(8000).any { it == 0.toByte() }) return "$head\nThis is not a text file."
        return "$head\n---\n" + body.toString(Charsets.UTF_8).limited()
    }

    private fun folders(path: String): List<String> = path.trim().split('/').filter(String::isNotEmpty).onEach { part ->
        if (part == "." || part == ".." || part.any(Char::isISOControl)) throw wrong("this path is not allowed")
    }

    /** The first entry is the folder itself. */
    private fun files(xml: String): List<String> = try {
        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            setInput(xml.reader())
        }
        buildList {
            var name = ""; var size = "-"; var folder = false
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.namespace != "DAV:" && parser.eventType != XmlPullParser.TEXT) continue
                if (parser.eventType == XmlPullParser.START_TAG) when (parser.name) {
                    "response" -> { name = ""; size = "-"; folder = false }
                    "href" -> name = "http://x".toHttpUrl().resolve(parser.nextText().trim())?.pathSegments?.lastOrNull(String::isNotEmpty).orEmpty()
                    "getcontentlength" -> size = parser.nextText().ifBlank { "-" }
                    "collection" -> folder = true
                } else if (parser.eventType == XmlPullParser.END_TAG && parser.name == "response") {
                    add("$name${if (folder) "/" else " ($size bytes)"}")
                }
            }
        }
    } catch (_: XmlPullParserException) {
        throw unreadable("Nextcloud")
    }

    // OPNsense

    private suspend fun firewall(entry: ConnectorEntry, path: String): JsonElement? =
        get("OPNsense", entry.address.toHttpUrl().newBuilder().addPathSegments(path).build(),
            mapOf("Authorization" to ConnectorHttp.basic(entry.user, entry.secret)), entry.certificate)

    private suspend fun firewallStatus(entry: ConnectorEntry): String {
        val status = firewall(entry, "api/core/firmware/status")
        val product = status["product"]
        val updates = (status["all_packages"] as? JsonObject)?.size ?: status["all_packages"].items.size
        return "OPNsense: ${product["product_version"].text ?: status["product_version"].text ?: "version unknown"}" +
            product["product_nickname"].text?.let { " \"$it\"" }.orEmpty() +
            status["status_msg"].text?.takeIf(String::isNotBlank)?.let { "\n" + readable(it) }.orEmpty() +
            (if (updates > 0) "\n$updates packages can be updated." else "") +
            status["last_check"].text?.let { "\nLast check for updates: $it" }.orEmpty()
    }

    private suspend fun firewallServices(): String {
        val rows = firewall(open(Connector.OPNSENSE), "api/core/service/search")["rows"].items
        if (rows.isEmpty()) return "OPNsense: no services reported."
        val stopped = rows.count { it["running"].text != "1" }
        return "OPNsense services (${rows.size}, $stopped not running):" + rows.sortedBy { it["running"].text }.lines {
            "${it["name"].text}: ${if (it["running"].text == "1") "running" else "not running"} (${it["description"].text})"
        }
    }

    // Shared

    private fun open(connector: Connector): ConnectorEntry = connectors.active(connector)
        ?: throw ConnectorException(Kind.REFUSED, "Error: ${connector.title} is not connected. The user can connect it in Settings, Connections.")

    /** A token can end early, for example because the user changed their password. One new one is worth a try. */
    private suspend fun <T> withToken(connector: Connector, use: suspend (String) -> T): T {
        open(connector)
        return try {
            use(connectors.token(connector))
        } catch (_: Expired) {
            connectors.forgetToken(connector)
            try { use(connectors.token(connector)) } catch (_: Expired) { throw refused(connector.title) }
        }
    }

    /** HTTP 401: the token is not valid now. */
    private class Expired : Exception()

    private suspend fun get(service: String, host: String, path: String, headers: Map<String, String>, vararg query: Pair<String, String>): JsonElement? {
        val url = host.toHttpUrl().newBuilder().addPathSegments(path)
        query.forEach { (name, value) -> url.addQueryParameter(name, value) }
        return get(service, url.build(), headers)
    }

    private suspend fun get(service: String, url: HttpUrl, headers: Map<String, String>, certificate: String = ""): JsonElement {
        val reply = http.send(service, url, headers + ("Accept" to (headers["Accept"] ?: "application/json")), certificate = certificate)
        if (reply.status == 401 && service in SIGNED_IN) throw Expired()
        verify(service, reply)
        return reply.json() ?: throw unreadable(service)
    }

    private fun verify(service: String, reply: ConnectorReply) {
        if (reply.ok) return
        val answer = reply.json()
        val detail = (answer["error"]["message"].text ?: answer["message"].text)?.take(200)?.let { ": $it" }.orEmpty()
        throw when (reply.status) {
            401, 403 -> ConnectorException(Kind.REFUSED, "Error: $service refused access (HTTP ${reply.status})$detail. " +
                "The user can check the connection and its rights in the settings.")
            404 -> ConnectorException(Kind.OTHER, "Error: $service has nothing there (HTTP 404)$detail")
            in 300..399 -> ConnectorException(Kind.ADDRESS, "Error: $service sends visitors to another address. Enter the final address in the settings.")
            else -> ConnectorException(Kind.OTHER, "Error: $service answered HTTP ${reply.status}$detail")
        }
    }

    private fun refused(service: String) =
        ConnectorException(Kind.REFUSED, "Error: $service no longer accepts the sign-in. The user can connect it again in the settings.")
    private fun unreadable(service: String) = ConnectorException(Kind.OTHER, "Error: the answer of $service could not be read.")
    private fun wrong(why: String) = ConnectorException(Kind.OTHER, "Error: $why.")
    private fun bearer(token: String) = mapOf("Authorization" to "Bearer $token")

    private fun JsonObject.needed(name: String) = this[name].text?.trim()?.takeIf(String::isNotEmpty) ?: throw wrong("$name is missing")
    private fun JsonObject.word(name: String) = needed(name).takeIf { it.matches(Regex("(?!\\.{1,2}$)[A-Za-z0-9._-]{1,100}")) } ?: throw wrong("$name is not valid")
    private fun JsonObject.count(name: String, usual: Int, most: Int) = (this[name].text?.toDoubleOrNull()?.toInt() ?: usual).coerceIn(1, most)

    private fun <T> Iterable<T>.lines(line: (T) -> String) = joinToString("") { "\n  " + line(it).replace('\n', ' ') }
    private fun String.limited() = if (length <= TEXT) this else take(TEXT) + "\n... (cut off after $TEXT characters)"
    private fun readable(html: String) =
        HtmlCompat.fromHtml(html.replace(HIDDEN, " "), HtmlCompat.FROM_HTML_MODE_COMPACT).toString().replace(Regex("\\n{3,}"), "\n\n").trim()

    private fun today() = LocalDate.now(zone()).atStartOfDay(zone()).let { it to it.plusDays(1) }
    private fun java.time.ZonedDateTime.iso() = DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(this)

    private companion object {
        const val ROWS = 150
        const val TEXT = 60_000
        val SIGNED_IN = setOf("Google", "Microsoft")
        val HIDDEN = Regex("<(style|script|head)\\b.*?</\\1\\s*>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        const val PROPERTIES = """<?xml version="1.0"?><d:propfind xmlns:d="DAV:"><d:prop><d:getcontentlength/><d:resourcetype/></d:prop></d:propfind>"""
    }
}
