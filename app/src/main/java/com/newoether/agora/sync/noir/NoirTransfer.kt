package com.newoether.agora.sync.noir

import android.content.Context
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File

/** Moves one chat as pieces. An interrupted transfer continues from the pieces already moved. */
internal class NoirTransfer(context: Context, private val archive: NoirArchiveHistory) {
    private val folder = File(context.cacheDir, "noir-sync-pieces")

    suspend fun upload(
        api: NoirSyncApi,
        localId: String,
        remoteId: String,
        expected: Long,
        base: String?,
        operation: String,
        beforeCommit: () -> Unit,
    ): NoirArchiveRevision {
        val file = archive.temp()
        try {
            archive.export(localId, remoteId, file, expected)
            val members = linkedMapOf<String, MutableList<NoirPiece>>()
            NoirPieces.forEach(file) { member, piece, _ -> members.getOrPut(member) { mutableListOf() } += piece }
            val missing = api.missingPieces(members.values.flatten().map { it.hash }.distinct()).toMutableSet()
            val frames = ByteArrayOutputStream()
            if (missing.isNotEmpty()) NoirPieces.forEach(file) { _, piece, bytes ->
                if (!missing.remove(piece.hash)) return@forEach
                NoirPieces.writeFrame(frames, bytes)
                if (frames.size() >= BATCH) {
                    api.storePieces(frames.toByteArray())
                    frames.reset()
                }
            }
            if (frames.size() > 0) api.storePieces(frames.toByteArray())
            beforeCommit()
            return api.commit(remoteId, base, operation, NoirManifest(members.map { (name, pieces) ->
                NoirMember(name, pieces.map { listOf(JsonPrimitive(it.hash), JsonPrimitive(it.size)) })
            }))
        } finally {
            file.delete()
        }
    }

    suspend fun download(
        api: NoirSyncApi,
        remoteId: String,
        localId: String,
        expected: Long?,
        native: Boolean = false,
    ): String {
        val (revision, manifest) = api.manifest(remoteId, native)
        val wanted = manifest.members.flatMap { it.list() }.associateBy { it.hash }
        check(wanted.keys.all { hash -> hash.length == 64 && hash.all { it in '0'..'9' || it in 'a'..'f' } } &&
            wanted.values.all { it.size in 1..NoirPieces.PIECE }) { "NOIR sent an invalid chat description." }
        folder.mkdirs()
        folder.listFiles().orEmpty().forEach { if (wanted[it.name]?.size?.toLong() != it.length()) it.delete() }
        val file = archive.temp()
        try {
            if (expected != null) {
                // The phone usually has most of the chat already, so take those pieces from here.
                archive.export(localId, remoteId, file, expected, partial = true)
                NoirPieces.forEach(file) { _, piece, bytes -> if (piece.hash in wanted) store(piece, bytes) }
            }
            val batch = mutableListOf<NoirPiece>()
            suspend fun fetch() {
                if (batch.isEmpty()) return
                NoirPieces.readFrames(api.fetchPieces(batch.map { it.hash }), batch, ::store)
                batch.clear()
            }
            for (piece in wanted.values) {
                if (File(folder, piece.hash).exists()) continue
                if (batch.size == MAX_PIECES || batch.sumOf { it.size } + piece.size > BATCH) fetch()
                batch += piece
            }
            fetch()
            NoirPieces.join(manifest, folder, file)
            archive.restore(remoteId, localId, file, expected)
            folder.deleteRecursively()
            return revision
        } finally {
            file.delete()
        }
    }

    private fun store(piece: NoirPiece, bytes: ByteArray) {
        val target = File(folder, piece.hash)
        if (target.exists()) return
        val part = File(folder, "part")
        part.writeBytes(bytes)
        check(part.renameTo(target)) { "Could not save a chat piece on this device." }
    }

    private companion object {
        const val BATCH = 4 * 1024 * 1024
        const val MAX_PIECES = 200
    }
}
