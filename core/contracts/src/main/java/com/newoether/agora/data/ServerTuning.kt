package com.newoether.agora.data

import com.newoether.agora.api.EngineFields
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** What a server is optimised for. The first four are offers of NOIR, with [OWN] the user picks single things. */
@Serializable
enum class ServerEngine {
    /** The address decides whether it is one's own server, the test finds out which engine it runs. */
    @SerialName("auto") AUTO,
    @SerialName("strata") STRATA,
    /** Also everything that is built on it, such as LM Studio. */
    @SerialName("llama") LLAMA,
    /** A paid service: nothing that costs extra. */
    @SerialName("api") API,
    @SerialName("own") OWN,
    @SerialName("off") OFF,
}

@Serializable
enum class ServerPick {
    /** The time stands at each message, so that the beginning stays the same. */
    @SerialName("steady") STEADY,
    @SerialName("thinking") THINKING,
    @SerialName("ahead") AHEAD,
    /** Titles wait for the answer. */
    @SerialName("wait") WAIT,
    /** Side jobs tell Strata not to remember them. */
    @SerialName("side") SIDE,
}

/** What the test of a server found out. Times are until the first word. */
@Serializable
data class ServerCheck(
    val at: Long,
    val model: String,
    /** Length of the long text, as told by the server or estimated. */
    val tokens: Int,
    val firstMs: Long,
    /** The same chat with one more question. */
    val nextMs: Long,
    /** The server reuses what it has read before. */
    val keeps: Boolean,
    /** It does so only if the thinking of earlier answers is sent back. */
    val keepsWithThinking: Boolean = false,
    /** It does so only if the request has no tools. */
    val keepsWithoutTools: Boolean = false,
    /** It does so only now and then: it has several slots and does not find the one that knows the chat. */
    val keepsSometimes: Boolean = false,
    /** It still knows the chat after another, short request. */
    val keepsAfterOther: Boolean = true,
    /** It answers two requests at the same time. */
    val together: Boolean = false,
    val writesPerSecond: Float? = null,
    /** [ServerEngine.STRATA] or [ServerEngine.LLAMA], if the server says so. */
    val engine: ServerEngine? = null,
) {
    val readsPerSecond: Int get() = (tokens * 1000L / firstMs.coerceAtLeast(1)).toInt()
}

/** One server. [auto] is null as long as nobody has chosen: then the address decides. */
@Serializable
data class ServerTuning(
    /** The switch of versions before 0.8.7.8. */
    val auto: Boolean? = null,
    val check: ServerCheck? = null,
    val engine: ServerEngine? = null,
    val picks: Set<ServerPick> = emptySet(),
) {
    val choice get() = engine ?: if (auto == false) ServerEngine.OFF else ServerEngine.AUTO
}

/** What NOIR does by itself for a server of one's own, so that it does not have to read the same twice. */
data class ServerPlan(
    val on: Boolean = false,
    val check: ServerCheck? = null,
    val engine: ServerEngine = ServerEngine.AUTO,
    val picks: Set<ServerPick> = emptySet(),
    /** For a request that no other one continues, such as a title. */
    val aside: Boolean = false,
) {
    private val own = engine == ServerEngine.OWN
    private val runs = engine.takeIf { it == ServerEngine.STRATA || it == ServerEngine.LLAMA } ?: check?.engine
    private val tested = check?.takeIf { on }
    private val reuses = tested != null && (tested.keeps || tested.keepsWithThinking)

    /** The beginning of the request stays the same: the time stands at each message instead of in the system prompt. */
    val steady get() = on
    val sendThinking get() = if (own) ServerPick.THINKING in picks else tested != null && !tested.keeps && tested.keepsWithThinking
    /** A title waits until the answer is there. */
    val oneAtATime get() = if (own) ServerPick.WAIT in picks else on && tested?.together != true
    /** Taking pictures out would make the server read everything after them again. */
    val keepsMedia get() = reuses

    /** Shortening old results changes the beginning. It only pays off if nothing is reused anyway. */
    fun shortens(chosen: Boolean) = if (tested == null || tested.keepsSometimes) chosen else !reuses
    fun readsAhead(chosen: Boolean) = when {
        own -> ServerPick.AHEAD in picks
        tested != null -> reuses
        // Both of them remember a chat, unless a test says otherwise.
        else -> on && (chosen || engine == ServerEngine.STRATA || engine == ServerEngine.LLAMA)
    }

    /** What is on now, so that the user can go on from there. */
    fun picksNow(readAhead: Boolean): Set<ServerPick> = if (own) picks else setOfNotNull(
        ServerPick.STEADY.takeIf { steady }, ServerPick.THINKING.takeIf { sendThinking }, ServerPick.AHEAD.takeIf { readsAhead(readAhead) },
        ServerPick.WAIT.takeIf { oneAtATime }, ServerPick.SIDE.takeIf { on && runs == ServerEngine.STRATA },
    )

    /** What goes along with a request. Only for an engine that is known to understand it. */
    fun fields(): EngineFields? = EngineFields(
        keepThinking = sendThinking && runs != null,
        cachePrompt = on && runs == ServerEngine.LLAMA,
        forget = aside && runs != ServerEngine.LLAMA && if (own) ServerPick.SIDE in picks else on && runs == ServerEngine.STRATA,
    ).takeIf { it != EngineFields() }
}
