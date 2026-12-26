package com.newoether.agora.data

import kotlinx.serialization.Serializable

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
) {
    val readsPerSecond: Int get() = (tokens * 1000L / firstMs.coerceAtLeast(1)).toInt()
}

/** One server. [auto] is null as long as nobody has chosen: then the address decides. */
@Serializable
data class ServerTuning(val auto: Boolean? = null, val check: ServerCheck? = null)

/** What NOIR does by itself for a server of one's own, so that it does not have to read the same twice. */
data class ServerPlan(val on: Boolean = false, val check: ServerCheck? = null) {
    private val tested = check?.takeIf { on }
    private val reuses = tested != null && (tested.keeps || tested.keepsWithThinking)

    /** The beginning of the request stays the same: the time stands at each message instead of in the system prompt. */
    val steady get() = on
    val sendThinking get() = tested != null && !tested.keeps && tested.keepsWithThinking
    /** A title waits until the answer is there. */
    val oneAtATime get() = on && tested?.together != true
    /** Taking pictures out would make the server read everything after them again. */
    val keepsMedia get() = reuses

    /** Shortening old results changes the beginning. It only pays off if nothing is reused anyway. */
    fun shortens(chosen: Boolean) = if (tested == null || tested.keepsSometimes) chosen else !reuses
    fun readsAhead(chosen: Boolean) = on && if (tested == null) chosen else reuses
}
