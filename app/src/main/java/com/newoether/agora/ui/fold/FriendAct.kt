package com.newoether.agora.ui.fold

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** How the friend, the small figure on the shoulder of a [FaceCharacter], is bent. Turns are in degrees, the rest in pixels of the picture. */
internal data class FriendPose(
    val lean: Float = 0f, val turn: Float = 0f, val nod: Float = 0f, val up: Float = 0f,
    val legs: Float = 0f, val ear: Float = 0f, val lids: Float = 0f, val mouth: Float = 0f, val reads: Float = 0f,
)

/** What it does when nothing else happens. One after the other, one in every round of [FACE_LOOP_MILLIS]. */
internal enum class FriendAct {
    LOOKS_UP, SWINGS, READS, STRETCHES, HOPS, WIGGLES, DANCES, NODS_OFF;

    /** [time] is the time within the round, from 0 to 1. It starts and ends every act in its usual place. */
    fun pose(time: Float): FriendPose {
        val part = ((time - START) / (END - START)).coerceIn(0f, 1f)
        if (part == 0f || part == 1f) return FriendPose()
        val much = (sin(part * PI.toFloat()) * 1.6f).coerceAtMost(1f).let { it * it * (3 - 2 * it) }
        fun beat(count: Int) = sin(part * count * 2f * PI.toFloat())
        return when (this) {
            LOOKS_UP -> FriendPose(lean = -2f * much, turn = -11f * much, nod = -3f * much, ear = -4f * much)
            SWINGS -> FriendPose(legs = 11f * much * beat(4), lean = 1.5f * much * beat(2), turn = 2f * much * beat(2))
            READS -> FriendPose(turn = 5f * much * beat(3), nod = 5f * much, reads = much)
            STRETCHES -> FriendPose(lean = 4f * much, turn = 6f * much, nod = -4f * much, up = 5f * much, legs = 6f * much, lids = much, mouth = much, ear = 7f * much)
            HOPS -> FriendPose(up = 20f * abs(beat(2)) * much, legs = 7f * beat(2) * much, ear = -5f * much, mouth = 0.6f * much)
            WIGGLES -> FriendPose(ear = 9f * much * beat(6), turn = 3f * much)
            DANCES -> FriendPose(lean = 6f * much * beat(4), turn = -7f * much * beat(4), up = 6f * much * abs(beat(4)), legs = 7f * much * beat(4), lids = if (much > 0.9f) 1f else 0f)
            // Slowly down, and up with a start.
            NODS_OFF -> if (part < 0.8f) (part / 0.8f).let { FriendPose(turn = 8f * it, nod = 12f * it * it, lean = 2f * it, ear = 6f * it, lids = if (it > 0.45f) 1f else 0f) }
            else ((1f - part) / 0.2f).let { FriendPose(turn = 8f * it, nod = 12f * it * it, lean = 2f * it, up = 9f * sin(it * PI.toFloat()), ear = 6f * it - 9f * sin(it * PI.toFloat()), mouth = 0.5f * sin(it * PI.toFloat())) }
        }
    }

    companion object {
        private const val START = 0.28f
        private const val END = 0.86f
        fun of(round: Int): FriendAct = entries[round.mod(entries.size)]
    }
}
