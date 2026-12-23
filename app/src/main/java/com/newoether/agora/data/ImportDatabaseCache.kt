package com.newoether.agora.data

import android.app.ActivityManager
import android.content.Context
import com.newoether.agora.data.local.ChatDatabase

/**
 * Android gives a database about 2 MB of memory. The indexes of a large import do not fit in there, so the same pages
 * were read and written again and again. While an import writes, it gets more, depending on the phone.
 */
internal object ImportDatabaseCache {
    private const val MIN_KIB = 8 * 1024L
    private const val MAX_KIB = 64 * 1024L

    /** 1/64 of the memory of the phone, so 64 MB from 4 GB on. More made no difference. Never more than a quarter of what is free now. */
    fun kibFor(totalBytes: Long, freeBytes: Long, lowMemory: Boolean): Int = when {
        lowMemory -> MIN_KIB
        else -> minOf(totalBytes / 64, freeBytes / 4).div(1024).coerceIn(MIN_KIB, MAX_KIB)
    }.toInt()

    fun kibFor(context: Context): Int {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return MIN_KIB.toInt()
        val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        return kibFor(memory.totalMem, memory.availMem, manager.isLowRamDevice || memory.lowMemory)
    }

    /** Has to run inside a transaction, because each connection to the database has its own cache. */
    suspend fun <T> use(database: ChatDatabase, kib: Int, block: suspend () -> T): T {
        if (kib <= 0) return block()
        val db = database.openHelper.writableDatabase
        fun pragma(command: String): Long? = db.query("PRAGMA $command").use { if (it.moveToFirst()) it.getLong(0) else null }
        val before = pragma("cache_size") ?: return block()
        try {
            pragma("cache_size=-$kib")
            return block()
        } finally {
            pragma("cache_size=$before")
        }
    }
}
