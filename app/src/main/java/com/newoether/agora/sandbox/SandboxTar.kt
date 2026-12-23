package com.newoether.agora.sandbox

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermission
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants

private const val BUFFER_BYTES = 256 * 1024
private const val PERMISSION_BITS = 0x1FF
private const val OWNER_READ = 0x100
private const val OWNER_ALL = 0x1C0
/** PRoot stores a hard link as a link to a file with this name, because Android has none. */
private const val HARD_LINK_PREFIX = ".l2s."

private fun mode(path: Path): Int = Files.getPosixFilePermissions(path, NOFOLLOW_LINKS)
    .fold(0) { mode, permission -> mode or (OWNER_READ shr permission.ordinal) }

private fun permissions(mode: Int): Set<PosixFilePermission> =
    // The enum lists the bits from "owner reads" to "others execute", the same order as in the mode.
    PosixFilePermission.entries.filterTo(mutableSetOf()) { mode and (OWNER_READ shr it.ordinal) != 0 }

private fun setMode(path: Path, mode: Int) {
    Files.setPosixFilePermissions(path, permissions(mode))
}

internal fun move(from: File, to: File) {
    Files.move(from.toPath(), to.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
}

/** The user may have locked a file against themselves. The app owns it, so it can still read it. */
private inline fun <T> readable(path: Path, mode: Int, needed: Int, read: () -> T): T {
    val locked = mode and needed != needed
    if (locked) setMode(path, mode or needed)
    try {
        return read()
    } finally {
        if (locked) setMode(path, mode)
    }
}

internal suspend fun treeBytes(root: File): Long {
    val context = currentCoroutineContext()
    var bytes = 0L
    Files.walkFileTree(root.toPath(), object : SimpleFileVisitor<Path>() {
        override fun visitFile(path: Path, attributes: BasicFileAttributes): FileVisitResult {
            context.ensureActive()
            if (attributes.isRegularFile) bytes += attributes.size()
            return FileVisitResult.CONTINUE
        }

        override fun visitFileFailed(path: Path, error: IOException) = FileVisitResult.CONTINUE
    })
    return bytes
}

/** Links are stored as they are and never followed. Returns how many files could not be read. */
internal suspend fun writeSandboxTar(root: File, excluded: Set<String>, output: OutputStream, onBytes: (Int) -> Unit): Int {
    val context = currentCoroutineContext()
    val tar = TarArchiveOutputStream(output, "UTF-8").apply {
        setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
        setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
        setAddPaxHeadersForNonAsciiNames(true)
    }
    val buffer = ByteArray(BUFFER_BYTES)
    var unreadable = 0

    fun file(path: Path, name: String, mode: Int, attributes: BasicFileAttributes) {
        val entry = TarArchiveEntry(name)
        entry.size = attributes.size()
        entry.mode = mode
        entry.setModTime(attributes.lastModifiedTime().toMillis())
        val input = try {
            readable(path, mode, OWNER_READ) { Files.newInputStream(path, NOFOLLOW_LINKS) }
        } catch (_: IOException) {
            unreadable++
            return
        }
        input.use {
            tar.putArchiveEntry(entry)
            var left = entry.size
            while (left > 0) {
                context.ensureActive()
                val count = it.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                if (count < 0) break
                tar.write(buffer, 0, count)
                onBytes(count)
                left -= count
            }
            // The file got shorter meanwhile. Its size is already written, so zeros fill the rest.
            if (left > 0) {
                unreadable++
                buffer.fill(0)
                while (left > 0) {
                    val count = minOf(left, buffer.size.toLong()).toInt()
                    tar.write(buffer, 0, count)
                    left -= count
                }
            }
            tar.closeArchiveEntry()
        }
    }

    fun directory(directory: Path, prefix: String, mode: Int) {
        val children = try {
            readable(directory, mode, OWNER_ALL) { Files.newDirectoryStream(directory).use { it.toList() } }
        } catch (_: IOException) {
            unreadable++
            return
        }
        readable(directory, mode, OWNER_ALL) {
            for (child in children.sorted()) {
                context.ensureActive()
                val name = prefix + child.fileName
                try {
                    val attributes = Files.readAttributes(child, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                    when {
                        attributes.isSymbolicLink -> {
                            val entry = TarArchiveEntry(name, TarConstants.LF_SYMLINK)
                            entry.linkName = Files.readSymbolicLink(child).toString()
                            entry.setModTime(attributes.lastModifiedTime().toMillis())
                            tar.putArchiveEntry(entry)
                            tar.closeArchiveEntry()
                        }
                        attributes.isDirectory -> {
                            val childMode = mode(child)
                            val entry = TarArchiveEntry("$name/")
                            entry.mode = childMode
                            entry.setModTime(attributes.lastModifiedTime().toMillis())
                            tar.putArchiveEntry(entry)
                            tar.closeArchiveEntry()
                            if (name !in excluded) directory(child, "$name/", childMode)
                        }
                        attributes.isRegularFile -> file(child, name, mode(child), attributes)
                        // Sockets and pipes belong to a program that runs.
                    }
                } catch (_: java.nio.file.NoSuchFileException) {
                    // Deleted a moment ago.
                }
            }
        }
    }
    directory(root.toPath(), "", mode(root.toPath()))
    tar.finish()
    return unreadable
}

/** Applied last, because a directory without write permission could not be filled. */
internal class SandboxDirectory(val path: String, private val mode: Int, private val modified: Long) {
    fun apply(directory: File) {
        if (!Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS)) return
        Files.setLastModifiedTime(directory.toPath(), FileTime.fromMillis(modified))
        setMode(directory.toPath(), mode)
    }
}

internal class UnpackedTar(val directories: List<SandboxDirectory>, /** Entries that were left out. */ val refused: Int)

/**
 * Unpacks into the new directory [target]. Someone may have changed the archive on purpose, so an entry that
 * would leave [target] or is no ordinary file is left out and counted. No entry is written through a link.
 */
internal fun readSandboxTar(input: InputStream, target: File, link: (String) -> String, onBytes: (Int) -> Unit): UnpackedTar {
    if (!target.mkdirs()) throw IOException("Cannot create ${target.name}")
    val tar = TarArchiveInputStream(input, "UTF-8")
    val root = target.toPath()
    val known = hashSetOf("")
    val directories = mutableListOf<SandboxDirectory>()
    val buffer = ByteArray(BUFFER_BYTES)
    var refused = 0

    /** The name without "./", or null if it could lead somewhere else. */
    fun safe(name: String): String? {
        val parts = name.trimEnd('/').split('/').filter { it != "." }
        return if (parts.any { it.isEmpty() || it == ".." || '\u0000' in it }) null else parts.joinToString("/")
    }

    /** Only directories that were made here count, so a link is never one. */
    fun directory(name: String): Boolean {
        if (name in known) return true
        if (!directory(name.substringBeforeLast('/', ""))) return false
        val path = root.resolve(name)
        if (Files.exists(path, NOFOLLOW_LINKS)) return false
        Files.createDirectory(path)
        return known.add(name)
    }

    fun unpack(entry: TarArchiveEntry): Boolean {
        val name = safe(entry.name) ?: return entry.name.trim('/', '.').isEmpty() && ".." !in entry.name && !entry.name.startsWith('/')
        if (name.isEmpty()) return true
        val path = root.resolve(name)
        val modified = entry.lastModifiedDate.time
        if (entry.isDirectory) {
            if (!directory(name)) return false
            directories += SandboxDirectory(name, entry.mode and PERMISSION_BITS, modified)
            return true
        }
        if (name in known || !directory(name.substringBeforeLast('/', ""))) return false
        val source = if (entry.isLink) {
            // A computer that packed the files again stores hard links in its own way.
            safe(entry.linkName)?.takeIf { it.substringBeforeLast('/', "") in known }?.let(root::resolve)
                ?.takeIf { it != path && Files.isRegularFile(it, NOFOLLOW_LINKS) } ?: return false
        } else null
        val target = if (entry.isSymbolicLink) {
            runCatching { Paths.get(link(entry.linkName)) }.getOrNull()?.takeIf { entry.linkName.isNotEmpty() } ?: return false
        } else null
        if (source == null && target == null &&
            (!entry.isFile || entry.isFIFO || entry.isCharacterDevice || entry.isBlockDevice)
        ) return false
        // As with any tar file, a later entry replaces an earlier one.
        Files.deleteIfExists(path)
        when {
            source != null -> Files.copy(source, path, COPY_ATTRIBUTES)
            target != null -> Files.createSymbolicLink(path, target)
            else -> {
                Files.newOutputStream(path, CREATE_NEW, WRITE).use { output ->
                    while (true) {
                        val count = tar.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        onBytes(count)
                    }
                }
                Files.setLastModifiedTime(path, FileTime.fromMillis(modified))
                setMode(path, entry.mode and PERMISSION_BITS)
            }
        }
        return true
    }
    while (true) {
        val entry = tar.nextEntry ?: break
        onBytes(0)
        if (!unpack(entry)) refused++
    }
    return UnpackedTar(directories, refused)
}

/** Two phones use the same hidden names for hard links, so a merge needs ordinary files instead. */
internal fun separateHardLinks(root: File) {
    val hidden = mutableListOf<Path>()
    val links = mutableListOf<Path>()
    walk(root.toPath()) { path, attributes ->
        if (path.fileName.toString().startsWith(HARD_LINK_PREFIX)) hidden.add(path)
        else if (attributes.isSymbolicLink &&
            Files.readSymbolicLink(path).fileName?.toString().orEmpty().startsWith(HARD_LINK_PREFIX)
        ) links.add(path)
    }
    // The links already name the final directory, while the files are still in the staged one.
    val byName = hidden.groupBy { it.fileName.toString() }
    fun staged(link: Path): Path? {
        val target = Files.readSymbolicLink(link)
        val found = byName[target.fileName.toString()].orEmpty()
        return found.filter { target.endsWith(root.toPath().relativize(it)) }.maxByOrNull { it.nameCount }
    }
    for (path in links) {
        val content = staged(path)?.let { if (Files.isSymbolicLink(it)) staged(it) else it } ?: continue
        if (!Files.isRegularFile(content, NOFOLLOW_LINKS)) continue
        Files.delete(path)
        Files.copy(content, path, COPY_ATTRIBUTES)
    }
    hidden.forEach(Files::delete)
}

/** Adds what is missing in [target] and replaces older files. Nothing is deleted. */
internal fun mergeNewest(tree: SandboxBackup.StagedTree, target: File) {
    val from = tree.directory.toPath()
    val created = hashSetOf<String>()
    for (directory in tree.directories) {
        val path = target.toPath().resolve(directory.path)
        if (Files.exists(path, NOFOLLOW_LINKS)) continue
        // Below a file or a link that has the name of this directory, the phone's version stays.
        if (!Files.isDirectory(path.parent, NOFOLLOW_LINKS)) continue
        unlocked(path.parent) { Files.createDirectory(path) }
        created += directory.path
    }
    walk(from) { path, attributes ->
        val here = target.toPath().resolve(from.relativize(path).toString())
        if (!Files.isDirectory(here.parent, NOFOLLOW_LINKS) || !inside(target.toPath(), here.parent)) return@walk
        val current = if (Files.exists(here, NOFOLLOW_LINKS)) {
            Files.readAttributes(here, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        } else null
        val newer = current == null || current.isRegularFile && attributes.isRegularFile &&
            attributes.lastModifiedTime().toMillis() > current.lastModifiedTime().toMillis()
        if (newer) unlocked(here.parent) { move(path.toFile(), here.toFile()) }
    }
    tree.directories.asReversed().filter { it.path in created }.forEach { it.apply(File(target, it.path)) }
}

/** Whether no directory on the way is a link to somewhere else. */
private fun inside(root: Path, directory: Path): Boolean =
    generateSequence(directory) { it.parent }.takeWhile { it != root }.none(Files::isSymbolicLink)

private inline fun <T> unlocked(directory: Path, action: () -> T): T = readable(directory, mode(directory), OWNER_ALL, action)

private fun walk(root: Path, visit: (Path, BasicFileAttributes) -> Unit) {
    Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
        override fun visitFile(path: Path, attributes: BasicFileAttributes): FileVisitResult {
            visit(path, attributes)
            return FileVisitResult.CONTINUE
        }
    })
}

/** Also deletes directories that the user had locked. */
internal fun deleteUnlocked(directory: File) {
    val root = directory.toPath()
    if (!Files.exists(root, NOFOLLOW_LINKS)) return
    Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
        override fun visitFile(path: Path, attributes: BasicFileAttributes): FileVisitResult {
            Files.delete(path)
            return FileVisitResult.CONTINUE
        }

        override fun visitFileFailed(path: Path, error: IOException): FileVisitResult {
            if (!Files.isDirectory(path, NOFOLLOW_LINKS)) throw error
            setMode(path, OWNER_ALL)
            deleteUnlocked(path.toFile())
            return FileVisitResult.CONTINUE
        }

        override fun preVisitDirectory(path: Path, attributes: BasicFileAttributes): FileVisitResult {
            val mode = mode(path)
            if (mode and OWNER_ALL != OWNER_ALL) setMode(path, mode or OWNER_ALL)
            return FileVisitResult.CONTINUE
        }

        override fun postVisitDirectory(path: Path, error: IOException?): FileVisitResult {
            if (error != null) throw error
            Files.delete(path)
            return FileVisitResult.CONTINUE
        }
    })
}
