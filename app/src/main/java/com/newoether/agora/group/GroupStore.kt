package com.newoether.agora.group

import android.content.Context
import com.newoether.agora.util.DebugLog
import com.newoether.agora.util.SecretCrypto
import java.io.File
import java.io.IOException
import kotlinx.serialization.encodeToString

/** Seats and what was written, on this phone only. The keys are encrypted and are in no backup. */
internal interface GroupStore {
    fun seats(): List<SavedSeat>
    fun save(seat: SavedSeat)
    fun delete(id: String)
    fun messages(id: String): List<GroupMessage>
    fun append(id: String, messages: List<GroupMessage>)

    companion object {
        /** Messages that are kept and shown. */
        const val KEEP = 2_000
    }
}

internal class GroupFiles(
    private val folder: File,
    private val seal: (String) -> String? = { SecretCrypto.encrypt(it).takeIf(SecretCrypto::isEncrypted) },
    private val open: (String) -> String = SecretCrypto::decrypt,
) : GroupStore {
    constructor(context: Context) : this(File(context.noBackupFilesDir, "groups"))

    private fun seatFile(id: String) = File(folder, "$id.seat")
    private fun chatFile(id: String) = File(folder, "$id.chat")

    @Synchronized
    override fun seats(): List<SavedSeat> = folder.listFiles { file -> file.name.endsWith(".seat") }.orEmpty().mapNotNull { file ->
        runCatching { groupJson.decodeFromString<SavedSeat>(open(file.readText())) }
            .onFailure { DebugLog.w("GroupFiles", "A group could not be read", it) }.getOrNull()
    }.sortedByDescending { it.created }

    @Synchronized
    override fun save(seat: SavedSeat) {
        require(seat.id.matches(Regex("[0-9a-f]{32}")))
        val sealed = seal(groupJson.encodeToString(seat)) ?: throw IOException("This phone could not encrypt the key of the group.")
        folder.mkdirs()
        val next = File(folder, "${seat.id}.new")
        next.writeText(sealed)
        if (!next.renameTo(seatFile(seat.id))) throw IOException("The group could not be saved.")
    }

    @Synchronized
    override fun delete(id: String) { seatFile(id).delete(); chatFile(id).delete() }

    @Synchronized
    override fun messages(id: String): List<GroupMessage> = runCatching {
        chatFile(id).takeIf(File::exists)?.useLines { lines ->
            lines.mapNotNull { line -> runCatching { groupJson.decodeFromString<GroupMessage>(line) }.getOrNull() }.toList()
        }.orEmpty().takeLast(GroupStore.KEEP)
    }.getOrDefault(emptyList())

    @Synchronized
    override fun append(id: String, messages: List<GroupMessage>) {
        folder.mkdirs()
        chatFile(id).appendText(messages.joinToString("") { "\n" + groupJson.encodeToString(it) })
    }
}
