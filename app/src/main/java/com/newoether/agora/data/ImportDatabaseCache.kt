package com.newoether.agora.data

import android.app.ActivityManager
import android.content.Context
import android.database.sqlite.SQLiteFullException
import android.database.sqlite.SQLiteOutOfMemoryException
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

/**
 * When SQLite runs out of memory or storage, it undoes the transaction by itself. Android then tries the same again and
 * reports only that this failed. [block] gets a function for the work inside the transaction, whose error comes first.
 */
internal suspend fun <T> keepingFirstError(block: suspend (inside: suspend (suspend () -> T) -> T) -> T): T {
    var first: Throwable? = null
    return try {
        block { work ->
            try {
                work()
            } catch (error: Throwable) {
                first = error
                throw error
            }
        }
    } catch (error: Throwable) {
        val cause = first ?: throw error
        if (cause !== error) cause.addSuppressed(error)
        throw cause
    }
}

/** For the user, when the chats could not be written. The transaction was undone at this point. */
internal fun chatsNotImported(error: Throwable): String {
    val reason = when (error) {
        is SQLiteFullException -> "The phone does not have enough free storage"
        is SQLiteOutOfMemoryException, is OutOfMemoryError -> "The phone does not have enough free memory"
        else -> error.localizedMessage ?: "Unknown error"
    }
    return "Conversations: ${reason.trimEnd('.')}. The chats on this phone were not changed."
}
