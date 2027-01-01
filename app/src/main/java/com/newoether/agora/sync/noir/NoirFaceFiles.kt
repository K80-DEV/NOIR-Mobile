package com.newoether.agora.sync.noir

import android.content.Context
import android.content.SharedPreferences
import com.newoether.agora.data.FaceKind
import com.newoether.agora.data.FoldSettingsStore
import com.newoether.agora.ui.fold.CharacterFile
import com.newoether.agora.ui.fold.faceFile
import com.newoether.agora.ui.fold.keepFacePicture
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable

/** [sha256] is empty if the server has none. */
@Serializable
internal data class NoirStoredFile(val sha256: String)

/** A file that the face needs. [chosen] is the one that the user took, [keep] makes another one the chosen one and is false if it cannot be shown. */
internal class FacePart(val kind: FaceKind, val chosen: suspend () -> File?, val keep: suspend (ByteArray) -> Boolean)

internal fun faceParts(context: Context, settings: FoldSettingsStore) = listOf(
    FacePart(FaceKind.CHARACTER, { settings.settings.first().faceCharacter.takeIf { it != 0L }?.let { CharacterFile.of(context, it) } }) { bytes ->
        val id = CharacterFile.keep(context, bytes)
        if (id != null) settings.change { it.copy(faceCharacter = id) }
        id != null
    },
    FacePart(FaceKind.PICTURE, { settings.settings.first().facePicture.takeIf { it != 0L }?.let { faceFile(context) } }) { bytes ->
        keepFacePicture(context, bytes).also { kept -> if (kept) settings.change { it.copy(facePicture = System.currentTimeMillis()) } }
    },
)

/**
 * The own picture and the chosen character are the same on this phone and on the own NOIR server. Other imported
 * characters stay here. Which kind of face is shown is a setting of its own, see NoirSyncLibrary. [seen] remembers what
 * both had after the last time.
 */
internal class NoirFaceFiles(private val seen: SharedPreferences, private val face: suspend () -> FaceKind, private val parts: List<FacePart>) {
    /** How many were changed on one of the two sides. [account] is a name for the account in [seen]. */
    suspend fun sync(api: NoirSyncApi, account: String): Int = try {
        parts.sumOf { sync(api, "face:${it.kind.key}:$account", it) }
    } catch (failure: NoirHttpException) {
        // A server from before there were any.
        if (failure.status == 404) 0 else throw failure
    }

    private suspend fun sync(api: NoirSyncApi, key: String, part: FacePart): Int {
        val before = seen.getString(key, null).orEmpty()
        val bytes = part.chosen()?.takeIf { it.isFile }?.readBytes()
        val here = bytes?.let(::hash).orEmpty()
        val there = api.faceFile(part.kind).sha256
        fun settled(hash: String) = seen.edit().putString(key, hash).apply()
        when {
            here == there -> {
                if (here != before) settled(here)
                return 0
            }
            // Removed there. The file here is kept, and goes back only if it is still the face: nothing gets lost that way.
            there.isEmpty() && here == before && face() != part.kind -> return 0
            // Removed here.
            bytes == null && there == before -> api.removeFaceFile(part.kind)
            // Changed there, or never here.
            bytes == null || here == before && there.isNotEmpty() -> {
                val found = api.fetchFaceFile(part.kind)
                // One that this version cannot show is not asked for again.
                if (!part.keep(found)) { settled(there); return 0 }
                settled(part.chosen()?.readBytes()?.let(::hash) ?: there)
                return 1
            }
            // Changed here, or on both sides: nobody wants to be asked about a face, and the phone wins.
            else -> api.sendFaceFile(part.kind, bytes, here)
        }
        settled(here)
        return 1
    }

    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
