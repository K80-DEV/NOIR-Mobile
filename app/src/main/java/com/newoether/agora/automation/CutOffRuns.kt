package com.newoether.agora.automation

/** The runs of tasks that an update of the app cut off in the middle. They go on instead of failing. */
interface CutOffRuns {
    suspend fun has(conversationId: String): Boolean

    /** Like [has], but true only once. */
    suspend fun take(conversationId: String): Boolean
}
