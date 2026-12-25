package com.newoether.agora.group

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

@Serializable
internal data class HostMember(
    val id: String, val secret: String, val name: String, val ai: String = "", val state: String = "in",
    val muted: Boolean = false,
    /** Messages up to this one were written before this member came, and stay unknown to them. */
    val first: Long = 0,
)

@Serializable internal data class HostInvite(val id: String, val secret: String, val uses: Int, val until: Long)

/** A group that this phone hosts. */
@Serializable
internal data class HostedGroup(
    val id: String, val title: String,
    /** The host's own member id. */
    val own: String,
    val open: Boolean = true, val internet: Boolean = false, val aiLimit: Int = 6, val askJoin: Boolean = true,
    val members: List<HostMember> = emptyList(), val invites: List<HostInvite> = emptyList(),
)

@Serializable internal data class HostPort(val port: Int, val addresses: List<String>, val keys: String, val password: String, val fingerprint: String)
@Serializable private class HostLine(val m: GroupMessage, val n: String = "")

/** What the host keeps, encrypted with the phone's key like the seats. The messages are in files that only the app can read. */
internal class GroupHostFiles(private val folder: File, private val seal: (String) -> String?, private val open: (String) -> String) {
    private fun read(file: File) = runCatching { open(file.readText()) }.getOrNull()

    private fun write(name: String, text: String) {
        val sealed = seal(text) ?: throw IOException("This phone could not encrypt the keys of the group.")
        folder.mkdirs()
        val next = File(folder, "$name.new")
        next.writeText(sealed)
        if (!next.renameTo(File(folder, name))) throw IOException("The group could not be saved.")
    }

    fun groups(): List<HostedGroup> = folder.listFiles { file -> file.name.endsWith(".hosted") }.orEmpty()
        .mapNotNull { file -> read(file)?.let { runCatching { groupJson.decodeFromString<HostedGroup>(it) }.getOrNull() } }

    fun save(group: HostedGroup) = write("${group.id}.hosted", groupJson.encodeToString(group))
    fun port(): HostPort? = read(File(folder, "port")).let { text -> text?.let { runCatching { groupJson.decodeFromString<HostPort>(it) }.getOrNull() } }
    fun save(port: HostPort) = write("port", groupJson.encodeToString(port))
    fun delete(id: String) { File(folder, "$id.hosted").delete(); File(folder, "$id.log").delete() }

    fun messages(id: String): List<Pair<GroupMessage, String>> = runCatching {
        File(folder, "$id.log").takeIf(File::exists)?.useLines { lines ->
            lines.mapNotNull { runCatching { groupJson.decodeFromString<HostLine>(it) }.getOrNull() }.map { it.m to it.n }.toList()
        }
    }.getOrNull().orEmpty()

    fun append(id: String, message: GroupMessage, nonce: String) {
        folder.mkdirs()
        File(folder, "$id.log").appendText("\n" + groupJson.encodeToString(HostLine(message, nonce)))
    }
}

/**
 * The host of groups on this phone: the same requests, answers and rules as on a NOIR server
 * (`_gr_op`, `_gr_welcome`, `_gr_receive`). It gets no more than what is written in the chat.
 */
internal class GroupHome(
    private val files: GroupHostFiles,
    private val now: () -> Long,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Runs when a group was opened, closed, deleted or changed. */
    private val changed: () -> Unit = {},
) {
    private class Seen(val at: Long, val ai: String, val busy: Boolean)
    private class Session(val keys: GroupKeys, val who: String, val invite: Boolean, val near: Boolean, val until: Long) {
        val seen = mutableSetOf<Long>()
        var top = 0L
    }
    private class Row(val message: GroupMessage, val nonce: String)

    private val lock = Any()
    private val wake = MutableStateFlow(0L)
    private val sessions = LinkedHashMap<String, Session>()
    private val presence = mutableMapOf<String, Seen>()
    private val rows = mutableMapOf<String, MutableList<Row>>()
    private val limiter = GroupLimiter(now)
    private val _groups = MutableStateFlow(files.groups().associateBy { it.id })
    val groups: StateFlow<Map<String, HostedGroup>> = _groups.asStateFlow()

    val anyOpen get() = _groups.value.values.any { it.open }
    val anyInternet get() = _groups.value.values.any { it.open && it.internet }

    private fun put(group: HostedGroup) { files.save(group); _groups.update { it + (group.id to group) }; wake() }
    private fun wake() = wake.update { it + 1 }
    private fun messages(group: String) = rows.getOrPut(group) { files.messages(group).mapTo(mutableListOf()) { Row(it.first, it.second) } }

    private fun add(group: String, member: String, kind: String, name: String, text: String, aiOf: String = "", nonce: String = ""): Long {
        val all = messages(group)
        val message = GroupMessage((all.lastOrNull()?.message?.seq ?: 0) + 1, clock() / 1000.0, member, kind, name, aiOf, text)
        files.append(group, message, nonce)
        all += Row(message, nonce)
        return message.seq
    }

    private fun find(member: String): Pair<HostedGroup, HostMember>? =
        _groups.value.values.firstNotNullOfOrNull { group -> group.members.find { it.id == member && it.state != "out" }?.let { group to it } }

    // What the user of this phone does

    fun create(title: String, name: String, ai: String, internet: Boolean): Joined = synchronized(lock) {
        val shown = title(title)
        val names = listOf(GroupNames.checked(name), if (ai.isEmpty()) "" else GroupNames.checked(ai))
        GroupNames.free(emptyList(), names)
        val member = HostMember(newId(), randomBytes(32).toBase64(), names[0], names[1])
        val group = HostedGroup(newId(), shown, member.id, internet = internet, members = listOf(member))
        put(group)
        joined(group.id, member)
        changed()
        Joined(member.id, member.secret, shown, "in", group.id)
    }

    private fun joined(group: String, member: HostMember) {
        add(group, member.id, "note", member.name, "${member.name} joined${if (member.ai.isEmpty()) "" else " with the AI ${member.ai}"}.")
        wake()
    }

    private fun mine(id: String) = _groups.value[id] ?: throw GroupException("You do not host this group.")

    fun open(id: String, on: Boolean) {
        synchronized(lock) { put(mine(id).copy(open = on)); if (!on) cutOff() }
        changed()
    }

    fun delete(id: String) {
        synchronized(lock) { _groups.update { it - id }; rows.remove(id); files.delete(id); cutOff(); wake() }
        changed()
    }

    /** Ends the sessions of everybody whose group is not open any more. */
    private fun cutOff() {
        val alive = _groups.value.values.filter { it.open }.flatMap { group -> group.members.filter { it.state != "out" }.map { it.id } + group.invites.map { it.id } }.toSet()
        sessions.values.removeAll { it.who !in alive }
    }

    fun rules(id: String, title: String? = null, askJoin: Boolean? = null, internet: Boolean? = null, aiLimit: Int? = null) {
        synchronized(lock) {
            val old = mine(id)
            if (aiLimit != null && aiLimit !in 1..50) throw GroupException("The number of AI messages has to be between 1 and 50.")
            put(old.copy(title = title?.let(::title) ?: old.title, askJoin = askJoin ?: old.askJoin, internet = internet ?: old.internet, aiLimit = aiLimit ?: old.aiLimit))
            sessions.clear()      // everybody comes in again, and from the internet only if that is still allowed
        }
        changed()
    }

    fun admit(id: String, member: String) = synchronized(lock) {
        val group = mine(id)
        val who = group.members.find { it.id == member && it.state == "waits" } ?: throw GroupException("Nobody waits here.")
        val first = messages(id).lastOrNull()?.message?.seq ?: 0
        put(group.copy(members = group.members.map { if (it.id == member) it.copy(state = "in", first = first) else it }))
        joined(id, who)
    }

    fun mute(id: String, member: String, on: Boolean) = synchronized(lock) {
        val group = mine(id)
        put(group.copy(members = group.members.map { if (it.id == member) it.copy(muted = on) else it }))
    }

    fun remove(id: String, member: String, left: Boolean = false) = synchronized(lock) {
        val group = mine(id)
        val who = group.members.find { it.id == member && it.state != "out" } ?: throw GroupException("This person is not in the group.")
        put(group.copy(members = group.members.filterNot { it.id == member }))
        if (who.state == "in") add(id, member, "note", who.name, "${who.name} ${if (left) "left" else "was removed by the host"}.")
        sessions.values.removeAll { it.who == member }
        presence.remove(member)
        wake()
    }

    fun invite(id: String, port: HostPort, places: List<String>, uses: Int = 1, hours: Int = 24): GroupInvite = synchronized(lock) {
        require(uses in 1..MOST_MEMBERS && hours in 1..720)
        val group = mine(id)
        if (!group.open) throw GroupException("Open the group first.")
        if (places.isEmpty()) throw GroupException("This phone has no address in a network.")
        val invite = HostInvite(newId(), randomBytes(32).toBase64(), uses, clock() + hours * 3_600_000L)
        put(group.copy(invites = group.invites.filter { it.uses > 0 && it.until > clock() } + invite))
        GroupInvite(a = places.take(8), f = port.fingerprint, i = invite.id, s = invite.secret, t = group.title)
    }

    // What comes from the port

    /** The answer to a hello. Null for a stranger. [near]: from the own network or a VPN. */
    fun welcome(body: ByteArray, near: Boolean): ByteArray? = synchronized(lock) {
        val outer = groupJson.decodeFromString<Envelope>(body.decodeToString())
        val hello = outer.h.fromBase64()
        val ask = groupJson.decodeFromString<Hello>(hello.decodeToString())
        val open = _groups.value.values.filter { it.open && (near || it.internet) }
        val member = open.firstNotNullOfOrNull { group -> group.members.find { it.id == ask.id && it.state != "out" } }
        val invite = open.firstNotNullOfOrNull { group -> group.invites.find { it.id == ask.id && it.uses > 0 && it.until > clock() } }
        // A stranger takes as long as a wrong secret.
        val secret = (member?.secret ?: invite?.secret)?.fromBase64() ?: randomBytes(32)
        val right = MessageDigest.isEqual(GroupWire.mac(secret, "hello", hello), outer.m.fromBase64())
        if (!right || member == null && invite == null || ask.v != 1 || kotlin.math.abs(clock() / 1000 - ask.t) > 86_400) return null
        val session = randomBytes(16)
        val (answer, keys) = GroupWire.welcome(secret, hello, ask, session)
        val time = now()
        // Of one member only young sessions stay: the page of a client may still ask with them.
        sessions.values.removeAll { it.until < time || member != null && it.who == ask.id && it.until - time < SESSION_MS - 300_000 }
        while (sessions.size >= 500) sessions.remove(sessions.keys.first())
        sessions[session.toHexText()] = Session(keys, ask.id, member == null, near, time + SESSION_MS)
        answer
    }

    /** One sealed question. Null for anything that is not from a member. */
    suspend fun receive(body: ByteArray, near: Boolean): ByteArray? {
        if (body.size < 24 + 16) return null
        val id = body.copyOf(16)
        val number = (16 until 24).fold(0L) { sum, i -> (sum shl 8) or (body[i].toLong() and 0xff) }
        val session = synchronized(lock) { sessions[id.toHexText()] }?.takeIf { it.until > now() && (near || !it.near) } ?: return null
        val ask = groupJson.parseToJsonElement(GroupWire.open(session.keys.up, GroupWire.UP, number, id, body.copyOfRange(24, body.size)).decodeToString()).jsonObject
        synchronized(lock) {
            // Only after the check, so that a stranger cannot use up numbers.
            if (number < 1 || number <= session.top - 200 || !session.seen.add(number)) return null
            session.top = maxOf(session.top, number)
            session.seen.removeAll { it <= session.top - 200 }
        }
        val answer = try {
            buildJsonObject { put("ok", if (session.invite) join(session.who, ask) else ask(session.who, ask)) }
        } catch (refused: GroupException) {
            buildJsonObject { put("error", refused.message) }
        }
        return GroupWire.seal(session.keys.down, GroupWire.DOWN, number, id, groupJson.encodeToString(answer as JsonObject).toByteArray())
    }

    private fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull

    private fun join(invite: String, ask: JsonObject): JsonElement = synchronized(lock) {
        if (ask.text("op") != "join") throw GroupException("join first")
        val names = listOf(GroupNames.checked(ask.text("name")), ask.text("ai").orEmpty().let { if (it.isEmpty()) "" else GroupNames.checked(it) })
        val group = _groups.value.values.find { group -> group.open && group.invites.any { it.id == invite && it.uses > 0 && it.until > clock() } }
            ?: throw GroupException("This invite has run out.")
        if (group.members.size >= MOST_MEMBERS) throw GroupException("The group is full.")
        GroupNames.free(group.members.flatMap { listOf(it.name, it.ai) }, names)
        val first = messages(group.id).lastOrNull()?.message?.seq ?: 0
        val member = HostMember(newId(), randomBytes(32).toBase64(), names[0], names[1], if (group.askJoin) "waits" else "in", first = first)
        put(group.copy(members = group.members + member, invites = group.invites.map { if (it.id == invite) it.copy(uses = it.uses - 1) else it }.filter { it.uses > 0 }))
        if (!group.askJoin) joined(group.id, member)
        groupJson.encodeToJsonElement(Joined(member.id, member.secret, group.title, member.state, group.id))
    }

    /** One request of a member. Who it comes from is known from the key, never from what it says. */
    suspend fun ask(who: String, ask: JsonObject): JsonElement {
        val (group, member) = present(who)
        val op = ask.text("op")
        if (op == "poll") return poll(who, ask)
        if (member.state == "waits" && op != "leave") throw GroupException("The host has not let you in yet.")
        return when (op) {
            "say" -> say(group.id, who, ask)
            "leave" -> { remove(group.id, who, left = true); JsonPrimitive(true) }
            else -> throw GroupException("unknown request")
        }
    }

    private fun present(who: String): Pair<HostedGroup, HostMember> {
        val found = find(who) ?: throw GroupException("You are not in this group any more.")
        if (!found.first.open) throw GroupException("The group is closed.")
        return found
    }

    private suspend fun poll(who: String, ask: JsonObject): JsonElement {
        val ai = ask.text("ai")?.takeIf { it == "on" || it == "waits" } ?: "off"
        val busy = (ask["busy"] as? JsonPrimitive)?.booleanOrNull == true
        synchronized(lock) {
            val old = presence.put(who, Seen(now(), ai, busy))
            if (old == null || old.ai != ai || old.busy != busy || now() - old.at > PAUSE_MS) wake()
        }
        val end = now() + ((ask["wait"] as? JsonPrimitive)?.longOrNull ?: 0).coerceIn(0, POLL_SECONDS) * 1000
        while (true) {
            val before = wake.value
            val news = synchronized(lock) {
                val (group, member) = present(who)
                val inside = member.state == "in"
                val after = maxOf((ask["after"] as? JsonPrimitive)?.longOrNull ?: 0, member.first)
                val people = if (inside) people(group) else emptyList()
                val stamp = sha256(groupJson.encodeToString(people + GroupPerson("", group.title, member.state)).toByteArray()).toHexText().take(16)
                GroupNews(if (inside) messages(group.id).filter { it.message.seq > after }.take(100).map { it.message } else emptyList(), people, stamp, member.state, group.title, group.aiLimit)
            }
            if (news.messages.isNotEmpty() || news.stamp != ask.text("people") || now() >= end) return groupJson.encodeToJsonElement(news)
            // Also looks by itself: people go away without a word.
            withTimeoutOrNull(minOf(2_000L, maxOf(50L, end - now()))) { wake.first { it != before } }
        }
    }

    private fun people(group: HostedGroup) = group.members.map { member ->
        val seen = presence[member.id]
        val past = seen?.let { now() - it.at } ?: Long.MAX_VALUE
        // On, waits, off or muted, as everybody sees it.
        val ai = when {
            member.ai.isEmpty() -> ""
            member.muted -> "muted"
            past > GONE_MS || seen?.ai == "off" -> "off"
            past > PAUSE_MS || seen?.ai == "waits" -> "waits"
            else -> "on"
        }
        GroupPerson(member.id, member.name, member.ai, member.state, ai, seen?.busy == true && ai == "on", past < PAUSE_MS + 5_000)
    }

    private fun say(id: String, who: String, ask: JsonObject): JsonElement = synchronized(lock) {
        val (_, member) = present(who)
        val text = ask.text("text").orEmpty()
        val nonce = ask.text("nonce").orEmpty()
        val ai = ask.text("as") == "ai"
        if (text.isBlank() || text.length > GroupText.MOST) throw GroupException("A message has 1 to ${GroupText.MOST} characters.")
        if (!nonce.matches(NONCE)) throw GroupException("the message has no number")
        if (ai && member.muted) throw GroupException("The host has muted this AI.")
        if (ai && member.ai.isEmpty()) throw GroupException("You came without an AI.")
        val all = messages(id)
        val old = all.findLast { it.message.member == who && it.nonce == nonce }
        val seq = if (old != null) old.message.seq else {      // the answer got lost on the way, and the client asked again
            if (!limiter.allow("say|$who", 20, 30)) throw GroupException("Too many messages. Wait a moment.")
            // AIs that talk to each other cost money and never end by themselves.
            val row = all.asReversed().asSequence().map { it.message.kind }.takeWhile { it != "person" }.count { it == "ai" }
            if (ai && row >= mine(id).aiLimit) throw GroupException("limit: the AIs wait until a person writes again.")
            add(id, who, if (ai) "ai" else "person", if (ai) member.ai else member.name, text, if (ai) member.name else "", nonce)
        }
        wake()
        buildJsonObject { put("seq", seq) }
    }

    /** The host's own seat, without a way through the port. */
    fun local(member: String) = object : GroupHost {
        override suspend fun ask(ask: JsonObject, waitSeconds: Int) = this@GroupHome.ask(member, ask)
    }

    private fun title(value: String) = value.split(Regex("\\s+")).filter(String::isNotEmpty).joinToString(" ").take(80)
        .takeIf { it.isNotEmpty() && it.none(Char::isISOControl) } ?: throw GroupException("Please enter a name for the group.")

    private fun newId() = UUID.randomUUID().toString().replace("-", "")

    companion object {
        const val MOST_MEMBERS = 24
        const val PAUSE_MS = 20_000L
        const val GONE_MS = 60_000L
        const val SESSION_MS = 3_600_000L
        const val POLL_SECONDS = 10L
        private val NONCE = Regex("[0-9a-f]{32}")
    }
}

/** At most [burst] at once and then [perMinute]. */
internal class GroupLimiter(private val now: () -> Long) {
    private class Bucket(var tokens: Double, var at: Long)
    private val buckets = LinkedHashMap<String, Bucket>()

    @Synchronized
    fun allow(key: String, perMinute: Int, burst: Int): Boolean {
        val time = now()
        if (buckets.size > 2_000) buckets.values.removeAll { time - it.at > 600_000 }
        val bucket = buckets.getOrPut(key) { Bucket(burst.toDouble(), time) }
        bucket.tokens = minOf(burst.toDouble(), bucket.tokens + (time - bucket.at) * perMinute / 60_000.0)
        bucket.at = time
        if (bucket.tokens < 1) return false
        bucket.tokens -= 1
        return true
    }
}
