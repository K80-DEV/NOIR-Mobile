package com.newoether.agora.helper

import android.util.AtomicFile
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.TimeUnit

/** What was found, what still has to be read, and what was seen already. In no backup, and gone after 30 days. */
@Serializable
internal data class HelperState(
    val options: HelperOptions = HelperOptions(),
    val cards: List<Card> = emptyList(),
    val waiting: List<Incoming> = emptyList(),
    /** What was read, and when. Only marks, not the texts. */
    val seen: Map<String, Long> = emptyMap(),
    /** Since when each mailbox is looked at. Older mail is left alone. */
    val since: Map<String, Long> = emptyMap(),
)

internal class HelperStore(private val file: File, private val io: CoroutineDispatcher = Dispatchers.IO, private val now: () -> Long = System::currentTimeMillis) {
    private val one = Mutex()
    private var loaded = false
    private val _state = MutableStateFlow(HelperState())
    val state: StateFlow<HelperState> = _state.asStateFlow()

    suspend fun load(): HelperState = one.withLock { read() }

    private suspend fun read(): HelperState {
        if (!loaded) {
            _state.value = withContext(io) {
                try {
                    if (file.exists()) json.decodeFromString<HelperState>(AtomicFile(file).readFully().decodeToString()) else HelperState()
                } catch (damaged: Exception) {
                    DebugLog.w("Helper", "The list could not be read", damaged)
                    HelperState()
                }
            }
            loaded = true
        }
        return _state.value
    }

    /** Returns what is stored afterwards. */
    suspend fun update(change: (HelperState) -> HelperState): HelperState = one.withLock {
        val old = read()
        val new = tidy(change(old))
        if (new != old) {
            withContext(io) {
                file.parentFile?.mkdirs()
                val target = AtomicFile(file)
                val out = target.startWrite()
                try {
                    out.write(json.encodeToString(HelperState.serializer(), new).encodeToByteArray())
                    target.finishWrite(out)
                } catch (failure: Exception) {
                    target.failWrite(out)
                    throw failure
                }
            }
            _state.value = new
        }
        new
    }

    private fun tidy(state: HelperState): HelperState {
        val old = now() - TimeUnit.DAYS.toMillis(DAYS)
        return state.copy(
            cards = state.cards.filter { it.found > old || it.event == Step.DONE && it.appointment?.runCatching { finish().isAfter(java.time.LocalDateTime.now()) }?.getOrNull() == true }.takeLast(MOST_CARDS),
            waiting = state.waiting.filter { it.at > now() - TimeUnit.DAYS.toMillis(2) }.takeLast(MOST_WAITING),
            seen = state.seen.filterValues { it > old }.let { all -> if (all.size <= MOST_SEEN) all else all.entries.sortedBy { it.value }.takeLast(MOST_SEEN).associate { it.toPair() } },
            options = state.options.copy(quiet = state.options.quiet.filter { it.until > now() - TimeUnit.HOURS.toMillis(1) }),
        )
    }

    private companion object {
        const val DAYS = 30L
        const val MOST_CARDS = 200
        const val MOST_WAITING = 200
        const val MOST_SEEN = 4000
        val json = Json { ignoreUnknownKeys = true }
    }
}
