package com.newoether.agora.group

import android.content.Context
import com.newoether.agora.util.SecretCrypto
import com.newoether.agora.webui.webUiNetworkAddresses
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put

/** All groups of this phone: the ones it is in, and the ones it hosts. */
internal class GroupChats(
    folder: File,
    private val scope: CoroutineScope,
    private val brain: GroupBrain,
    private val now: () -> Long,
    private val ownAddresses: () -> List<String>,
    /** Asks for the service that keeps the app running, whenever [needed] may have become true. */
    private val keepRunning: () -> Unit,
    seal: (String) -> String? = { SecretCrypto.encrypt(it).takeIf(SecretCrypto::isEncrypted) },
    open: (String) -> String = SecretCrypto::decrypt,
) {
    constructor(context: Context, scope: CoroutineScope, brain: GroupBrain, keepRunning: () -> Unit) : this(
        File(context.noBackupFilesDir, "groups"), scope, brain, { android.os.SystemClock.elapsedRealtime() },
        { webUiNetworkAddresses(context).mapNotNull { it.hostAddress } }, keepRunning,
    )

    private val store = GroupFiles(folder, seal, open)
    private val hostFiles = GroupHostFiles(folder, seal, open)
    val home = GroupHome(hostFiles, now) { listen() }
    private val port = GroupPort(home, now)
    private val _portProblem = MutableStateFlow<String?>(null)
    val portProblem: StateFlow<String?> = _portProblem.asStateFlow()
    private val _seats = MutableStateFlow<List<GroupSeat>>(emptyList())
    val seats: StateFlow<List<GroupSeat>> = _seats.asStateFlow()
    private val shown = mutableSetOf<String>()

    /** The seat on screen, whose questions need no notification. */
    private val _visible = MutableStateFlow<String?>(null)
    val visible: StateFlow<String?> = _visible.asStateFlow()

    init {
        _seats.value = store.seats().map(::seat)
        if (home.anyOpen) listen()
    }

    private fun seat(saved: SavedSeat): GroupSeat {
        val hosted = home.groups.value[saved.group]?.takeIf { it.own == saved.member }
        val host = if (hosted != null) home.local(saved.member) else GroupLink(saved.addresses, saved.fingerprint, saved.member, saved.secret.fromBase64())
        val seat = GroupSeat(saved, host, store, brain, scope, now)
        // The AI goes off by itself in some cases, and then nothing has to run any more.
        scope.launch { var on = false; seat.view.collect { view -> val is_ = view.ai != AiState.OFF; if (on && !is_) settle(seat); on = is_ } }
        return seat
    }

    fun find(id: String) = _seats.value.find { it.id == id }
    fun isHost(seat: SavedSeat) = home.groups.value[seat.group]?.own == seat.member

    /** Whether the app has to keep running without a screen. */
    val needed get() = home.anyOpen || _seats.value.any { it.view.value.ai != AiState.OFF }

    // The screen and the phone

    fun show(id: String) {
        synchronized(shown) { shown += id }
        _visible.value = id
        find(id)?.start()
    }

    fun hide(id: String) {
        synchronized(shown) { shown -= id }
        if (_visible.value == id) _visible.value = null
        find(id)?.let(::settle)
    }

    private fun settle(seat: GroupSeat) {
        if (seat.view.value.ai == AiState.OFF && synchronized(shown) { seat.id !in shown }) seat.stop()
    }

    fun turn(id: String, on: Boolean) {
        find(id)?.turn(on)
        if (on) keepRunning()
    }

    val presence = GroupPresence(::away, ::back)

    fun away() = _seats.value.forEach { it.away() }
    fun back() = _seats.value.forEach { it.back() }
    fun allOff() = _seats.value.forEach { it.turn(false) }
    fun revokeAll() = _seats.value.forEach { it.revoke() }

    // Joining and leaving

    suspend fun join(invite: GroupInvite, name: String, ai: String, settings: GroupSettings): String {
        val own = GroupNames.checked(name)
        val ownAi = if (ai.isBlank()) "" else GroupNames.checked(ai)
        val door = GroupLink(invite.a, invite.f, invite.i, invite.s.fromBase64())
        val got = groupJson.decodeFromJsonElement<Joined>(door.ask(groupAsk("join") { put("name", own); put("ai", ownAi) }))
        require(got.member.matches(ID) && got.group.matches(ID) && got.secret.fromBase64().size == 32)
        return sit(got, own, ownAi, invite.a, invite.f, settings)
    }

    private suspend fun sit(got: Joined, name: String, ai: String, addresses: List<String>, fingerprint: String, settings: GroupSettings): String {
        val saved = SavedSeat(
            UUID.randomUUID().toString().replace("-", ""), got.group, got.title.take(80), name, ai, addresses, fingerprint,
            got.member, got.secret, settings, got.state, System.currentTimeMillis(),
        )
        withContext(Dispatchers.IO) { store.save(saved) }
        _seats.value = listOf(seat(saved)) + _seats.value
        return saved.id
    }

    /** Leaves if the host can be reached, and forgets the group here in any case. */
    suspend fun forget(id: String) {
        val seat = find(id) ?: return
        val saved = seat.view.value.seat
        seat.turn(false)
        if (isHost(saved)) home.delete(saved.group) else runCatching { seat.leave() }
        seat.stop()
        _seats.value = _seats.value - seat
        withContext(Dispatchers.IO) { store.delete(id) }
    }

    // Hosting

    fun port(): HostPort = synchronized(hostFiles) { hostFiles.port() ?: GroupPort.make().also(hostFiles::save) }

    suspend fun create(title: String, name: String, ai: String, internet: Boolean, settings: GroupSettings): String = withContext(Dispatchers.IO) {
        if (!GroupLink.SUPPORTED) throw GroupException("Group chats need Android 10 or newer.")
        val made = home.create(title, name.trim(), ai.trim(), internet)
        sit(made, GroupNames.checked(name), if (ai.isBlank()) "" else GroupNames.checked(ai), emptyList(), port().fingerprint, settings)
    }

    /** Opens the port while a group is open here, and closes it with the last one. */
    fun listen() {
        scope.launch(Dispatchers.IO) {
            synchronized(port) {
                if (!home.anyOpen) { port.close(); _portProblem.value = null; return@synchronized }
                if (port.isOpen) return@synchronized
                _portProblem.value = try { port.open(port()); null } catch (used: IOException) { port().port.toString() }
            }
            keepRunning()
        }
    }

    /** A new number, or other addresses for the invites. Members with the old number need a new invite. */
    suspend fun setPort(number: Int, addresses: List<String>) = withContext(Dispatchers.IO) {
        if (number !in 1024..65535 || addresses.size > 8) throw GroupException("The port has to be between 1024 and 65535, with up to eight addresses.")
        addresses.forEach { groupAddress(withPort(it, 1)) ?: throw GroupException("\"${it.take(80)}\" is not an address.") }
        val old = port()
        hostFiles.save(old.copy(port = number, addresses = addresses))
        if (number != old.port) synchronized(port) { port.close() }
        listen()
    }

    fun places(): List<String> = port().let { mine -> mine.addresses.ifEmpty { ownAddresses() }.map { withPort(it, mine.port) } }

    fun invite(group: String, uses: Int, hours: Int): String = home.invite(group, port(), places(), uses, hours).link()

    companion object {
        private val ID = Regex("[0-9a-f]{32}")

        /** An address may have a port of its own, for a router that changes it. */
        fun withPort(address: String, port: Int): String = when {
            Regex(".*]:\\d+").matches(address) || address.count { it == ':' } == 1 -> address
            address.count { it == ':' } > 1 && !address.startsWith("[") -> "[$address]:$port"
            else -> "$address:$port"
        }
    }
}
