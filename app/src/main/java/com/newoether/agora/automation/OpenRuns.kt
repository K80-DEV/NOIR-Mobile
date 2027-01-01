package com.newoether.agora.automation

import android.content.SharedPreferences

/**
 * The scheduled runs that began and did not end yet. Android stops a worker when the connection is lost, and ends the
 * app when it needs the memory. The worker then starts again with the same run, which is still here: it goes on
 * instead of being given up. Ends that follow quickly on each other are a fault of the run itself, so they are counted.
 */
class OpenRuns(private val saved: SharedPreferences, private val clock: () -> Long = System::currentTimeMillis) {
    private class Entry(val began: Long, val quickEnds: Int)

    private fun read(id: String): Entry? = saved.getString(id, null)?.split(':')?.let { parts ->
        Entry(parts[0].toLongOrNull() ?: return null, parts.getOrNull(1)?.toIntOrNull() ?: 0)
    }

    private fun quickEnds(entry: Entry) = if (clock() - entry.began in 0 until QUICK_MS) entry.quickEnds + 1 else 0

    /** True if this run was cut off and may go on. */
    fun has(id: String): Boolean = read(id)?.let { quickEnds(it) <= MOST_QUICK_ENDS } == true

    @Synchronized fun begin(id: String) {
        val now = clock()
        val quick = read(id)?.let(::quickEnds) ?: 0
        val edit = saved.edit()
        saved.all.keys.filter { key -> key != id && read(key)?.let { now - it.began < FORGET_MS } != true }.forEach(edit::remove)
        // At once: the app can end at any time.
        edit.putString(id, "$now:$quick").commit()
    }

    @Synchronized fun end(id: String) {
        if (saved.contains(id)) saved.edit().remove(id).commit()
    }

    companion object {
        const val QUICK_MS = 10 * 60_000L
        const val MOST_QUICK_ENDS = 5
        const val FORGET_MS = 14 * 24 * 3600_000L

        /** Only the AI reads this. */
        const val NOTE = "[NOIR, not the user: Your work on this task was cut off here, for example because the connection was lost " +
            "or Android ended the app. Go on with the task where it stopped. Check first what is already done, " +
            "because the last step may or may not have taken effect. Do not begin again and do not mention the interruption.]"
    }
}
