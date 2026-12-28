package com.newoether.agora.sandbox

import com.newoether.agora.data.BlockZip
import com.newoether.agora.data.NativeBackupArchive
import com.newoether.agora.data.NativeBackupFormat
import com.newoether.agora.data.readToEnd
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.SequenceInputStream
import java.util.Collections
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream

@Serializable
internal data class SandboxIndex(
    val version: Int = 1,
    /** The Linux system in use. */
    val selected: String = "",
    /** Where the app kept its files. PRoot's hard links contain this path. */
    val files: List<String> = emptyList(),
    val trees: List<SandboxTree> = emptyList(),
)

/** [name] is [SandboxBackup.HOME] or the ID of a Linux system. [parts] are the pieces of one tar file. */
@Serializable
internal data class SandboxTree(val name: String, val parts: List<String>, val bytes: Long = 0)

/** The files of the local sandbox in a backup. The caller makes sure that nothing changes them meanwhile. */
internal class SandboxBackup(private val filesDir: File) {
    private val workDir = File(filesDir, "sandbox-restore")
    private val selection = File(filesDir, "sandbox-distribution")

    private fun directory(name: String) = File(filesDir, if (name == HOME) "sandbox-home" else "$name-rootfs")

    private fun installed(): List<String> = NAMES.filter { directory(it).list()?.isNotEmpty() == true }

    fun exists(): Boolean = installed().isNotEmpty()

    suspend fun bytes(): Long = installed().sumOf { treeBytes(directory(it)) }

    /** Returns how many files could not be read. */
    suspend fun write(
        zip: ZipArchiveOutputStream,
        scratchDir: File,
        partBytes: Long = PART_BYTES,
        onProgress: (Float) -> Unit = {},
    ): Int {
        recover()
        val total = bytes().coerceAtLeast(1)
        var done = 0L
        var unreadable = 0
        val trees = installed().map { name ->
            val before = done
            BlockZip(zip, scratchDir).use { blocks ->
                val output = PartedOutput(blocks, name, partBytes)
                unreadable += writeSandboxTar(directory(name), if (name == HOME) emptySet() else NOT_ON_DISK, output) { count ->
                    done += count
                    onProgress((done.toFloat() / total).coerceAtMost(1f))
                }
                output.finish()
                SandboxTree(name, output.parts, done - before)
            }
        }
        val index = SandboxIndex(
            selected = selection.takeIf(File::isFile)?.readText()?.trim() ?: SandboxDistribution.ALPINE.id,
            files = filesPaths(), trees = trees,
        )
        zip.putArchiveEntry(ZipArchiveEntry(NativeBackupFormat.SANDBOX_INDEX_ENTRY))
        zip.write(json.encodeToString(index).toByteArray())
        zip.closeArchiveEntry()
        return unreadable
    }

    /** The same directory has two names on Android. A program may have stored either. */
    private fun filesPaths(): List<String> = listOf(filesDir.absolutePath, filesDir.canonicalPath).distinct()

    /** What an import with [replace] has to unpack. A Linux system cannot be merged, so the one on the phone stays. */
    fun wanted(index: SandboxIndex, replace: Boolean): List<SandboxTree> = index.trees.filter { tree ->
        tree.name in NAMES && (replace || tree.name == HOME || tree.name !in installed())
    }

    /** Unpacks and checks everything next to the sandbox. Nothing in it changes before [Staged.commit]. */
    fun stage(
        archive: NativeBackupArchive,
        index: SandboxIndex,
        replace: Boolean,
        checkActive: () -> Unit = {},
        onProgress: (Float) -> Unit = {},
    ): Staged {
        recover()
        val old = index.files.map { it.trimEnd('/') }.filter { it.length > 1 }
        fun here(target: String): String {
            val path = old.firstOrNull { target.startsWith("$it/") } ?: return target
            return filesDir.absolutePath + target.removePrefix(path)
        }
        try {
            val wanted = wanted(index, replace)
            val total = wanted.sumOf { it.bytes }.coerceAtLeast(1)
            var done = 0L
            var refused = 0
            val trees = wanted.map { tree ->
                val target = File(workDir, "new-${tree.name}")
                val parts = tree.parts.map { name ->
                    archive.stream(name) ?: throw IOException("$name is missing")
                }
                val unpacked = SequenceInputStream(Collections.enumeration(parts)).use { input ->
                    readSandboxTar(input, target, ::here) { count ->
                        checkActive()
                        done += count
                        onProgress((done.toFloat() / total).coerceAtMost(1f))
                    }.also { input.readToEnd() }
                }
                refused += unpacked.refused
                StagedTree(tree.name, target, unpacked.directories)
            }
            return Staged(trees, index.selected, replace, refused)
        } catch (error: Throwable) {
            deleteUnlocked(workDir)
            throw error
        }
    }

    internal class StagedTree(val name: String, val directory: File, val directories: List<SandboxDirectory>)

    inner class Staged(
        private val trees: List<StagedTree>,
        private val selected: String,
        private val replace: Boolean,
        /** Entries that would have left the sandbox. NOIR never writes any, so somebody changed the backup. */
        val refused: Int,
    ) {
        fun discard() = deleteUnlocked(workDir)

        /** Puts the unpacked files in place. */
        fun commit() {
            val before = installed()
            try {
                for (tree in trees) {
                    val target = directory(tree.name)
                    if (tree.name == HOME && !replace && target.isDirectory) {
                        separateHardLinks(tree.directory)
                        mergeNewest(tree, target)
                        continue
                    }
                    val previous = File(workDir, "old-${tree.name}")
                    if (target.exists()) move(target, previous)
                    move(tree.directory, target)
                    tree.directories.asReversed().forEach { it.apply(File(target, it.path)) }
                }
                select(before)
            } finally {
                recover()
            }
        }

        /** A merge leaves the user's choice alone unless that system is not installed. */
        private fun select(before: List<String>) {
            if (selected !in installed() || selected == HOME) return
            val current = selection.takeIf(File::isFile)?.readText()?.trim() ?: SandboxDistribution.ALPINE.id
            if (current == selected || !replace && current in before) return
            val next = File(filesDir, "sandbox-distribution.tmp")
            next.writeText(selected)
            move(next, selection)
        }
    }

    /** Removes what an interrupted import left. If it stopped between two moves, the previous files come back. */
    fun recover() {
        for (name in NAMES) {
            val previous = File(workDir, "old-$name")
            if (previous.isDirectory && !directory(name).exists()) move(previous, directory(name))
        }
        deleteUnlocked(workDir)
    }

    /** A long tar file becomes several entries. Each is packed next to the backup first, so it must not be too big. */
    private class PartedOutput(
        private val zip: BlockZip,
        private val name: String,
        private val limit: Long,
    ) : OutputStream() {
        val parts = mutableListOf<String>()
        private var left = 0L
        private var part: OutputStream? = null

        override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            var from = offset
            val end = offset + length
            while (from < end) {
                if (left == 0L) {
                    part?.close()
                    parts += "${NativeBackupFormat.SANDBOX_PREFIX}$name/%03d.tar".format(java.util.Locale.ROOT, parts.size)
                    part = zip.entry(parts.last())
                    left = limit
                }
                val count = minOf(left, (end - from).toLong()).toInt()
                checkNotNull(part).write(bytes, from, count)
                left -= count
                from += count
            }
        }

        fun finish() {
            part?.close()
        }
    }

    companion object {
        const val HOME = "home"
        private const val PART_BYTES = 128L shl 20
        private val NAMES = listOf(HOME) + SandboxDistribution.entries.map { it.id }
        /** Android provides these while the sandbox runs. */
        private val NOT_ON_DISK = setOf("proc", "sys", "dev", "mnt/shared")
        private val json = Json { ignoreUnknownKeys = true }

        fun index(archive: NativeBackupArchive): SandboxIndex? =
            archive[NativeBackupFormat.SANDBOX_INDEX_ENTRY]?.let { bytes ->
                runCatching { json.decodeFromString<SandboxIndex>(bytes.decodeToString()) }.getOrNull()
            }?.takeIf { it.version == 1 && it.trees.isNotEmpty() }
    }
}
