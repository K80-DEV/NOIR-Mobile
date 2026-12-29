package com.newoether.agora.sync.noir

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** A file as both sides describe it: its SHA-256, when it was changed, and whether it is a program. */
@Serializable
internal data class SandboxFile(val sha: String, val size: Long, val at: Long, val run: Boolean = false)

/** [skipped] is there but does not sync, [leftOut] counts what the server could not even name. [id] stays the same as long as it is the same sandbox. A new or reset one has another. */
internal data class SandboxListing(val files: Map<String, SandboxFile>, val leftOut: Int = 0, val id: String = "", val skipped: Set<String> = emptySet())

/** The sandbox folder of the account on the NOIR server. [base] is the hash that this phone knows; empty if the file is new. */
internal interface SandboxRemote {
    suspend fun list(): SandboxListing
    suspend fun fetch(path: String): ByteArray

    /** False if the server has something else there by now. */
    suspend fun put(path: String, bytes: ByteArray, file: SandboxFile, base: String): Boolean
    suspend fun delete(path: String, base: String): Boolean
}

internal data class SandboxSyncResult(val sent: Int = 0, val received: Int = 0, val deleted: Int = 0, val copies: Int = 0,
    /** Deletions that wait for a word of the user. */
    val waiting: Int = 0,
    /** Time was up before everything was done. */
    val more: Boolean = false)

/**
 * Keeps the home folder of the sandbox the same on the phone and on the NOIR server. [stateFile] holds what both sides had
 * after the last round, so that a new file on one side and a deleted file on the other can be told apart.
 */
internal class SandboxFilesSync(
    private val home: File,
    private val stateFile: File,
    private val remote: SandboxRemote,
    private val whileUnused: suspend (suspend () -> Unit) -> Boolean = { it(); true },
    /** Whether many deletions at once wait for the user. */
    private val asks: () -> Boolean = { false },
    /** No command can run in the sandbox during a round, so it ends after this time and the rest follows in the next one. */
    private val roundNanos: Long = 15_000_000_000L,
) {
    @Serializable
    private data class Known(val account: String = "", val server: String = "", val both: Map<String, String> = emptyMap(), val seen: Map<String, SandboxFile> = emptyMap(),
        /** The deletions that wait for an answer, and those that have one: true to delete, false to bring back. */
        val asked: Set<String> = emptySet(), val answers: Map<String, Boolean> = emptyMap())

    private val json = Json { ignoreUnknownKeys = true }

    private fun known(account: String) =
        runCatching { json.decodeFromString<Known>(stateFile.readText()) }.getOrNull()?.takeIf { it.account == account } ?: Known(account)

    private fun keep(next: Known) {
        val part = File(stateFile.path + ".part")
        part.writeText(json.encodeToString(next))
        Files.move(part.toPath(), stateFile.toPath(), REPLACE_EXISTING)
    }

    /** The answer to the deletions that the last round asked about, and to no others. */
    fun answer(account: String, delete: Boolean) {
        val known = known(account)
        if (known.asked.isNotEmpty()) keep(known.copy(asked = emptySet(), answers = known.answers + known.asked.associateWith { delete }))
    }

    /** One round for [account]. Null if the sandbox is busy. */
    suspend fun sync(account: String): SandboxSyncResult? {
        // Another account has another folder. Without a common past nothing is deleted.
        val known = known(account)
        val there = remote.list()
        var result = SandboxSyncResult()
        val both = known.both.toMutableMap()
        var here = Local(emptyMap(), emptySet())
        val answers = known.answers.toMutableMap()
        var asked = emptySet<String>()
        val finished = whileUnused {
            here = scan(known.seen)
            val until = System.nanoTime() + roundNanos
            // What is gone was deleted, even if it was everything. Only a new sandbox is filled again instead: on the server it has
            // another id. On the phone its folder does not exist yet; without the data of the app there is no common past either.
            val newHere = !home.isDirectory
            val newThere = there.leftOut > 0 || there.id.isEmpty() || there.id != known.server
            fun deleted(path: String): Boolean {
                val base = both[path] ?: return false
                val mine = here.files[path]?.sha
                val theirs = there.files[path]?.sha
                return mine == null && theirs == base || theirs == null && mine == base
            }
            val paths = (here.files.keys + there.files.keys + both.keys).filter { allowed(it) && !within(it, here.leftOut) && !within(it, there.skipped) }.sorted()
            // What comes back loses its past, so that it counts as new. Noted before the first file moves: if this round breaks off,
            // the next one must not take the missing half for deleted.
            both.keys.removeAll(paths.filterTo(HashSet()) {
                newHere && it !in here.files || newThere && it !in there.files || answers[it] == false && deleted(it)
            })
            val deletions = paths.filterTo(HashSet(), ::deleted)
            answers.keys.retainAll(deletions)
            val begun = known.copy(server = there.id, both = both.toMap(), answers = answers.toMap())
            if (begun != known) keep(begun)
            val open = deletions - answers.keys
            if (asks() && many(open.size, both.size)) asked = open
            for (path in paths) {
                currentCoroutineContextActive()
                if (path in asked) continue
                if (System.nanoTime() > until) { result = result.copy(more = true); break }
                val mine = here.files[path]
                val theirs = there.files[path]
                val base = both[path]
                if (mine?.sha == theirs?.sha) {
                    if (mine == null) both.remove(path) else both[path] = mine.sha
                    continue
                }
                val mineSame = mine?.sha == base
                val theirsSame = theirs?.sha == base
                when {
                    mine == null && theirsSame -> if (remote.delete(path, theirs!!.sha)) {
                        both.remove(path)
                        result = result.copy(deleted = result.deleted + 1)
                    }
                    theirs == null && mineSame -> if (removeHere(path, mine!!.sha)) {
                        both.remove(path)
                        result = result.copy(deleted = result.deleted + 1)
                    }
                    // A change counts more than a deletion.
                    mine == null || mineSame && theirs != null -> if (receive(path, theirs!!, mine?.sha)) {
                        both[path] = theirs.sha
                        result = result.copy(received = result.received + 1)
                    }
                    theirs == null || theirsSame -> if (send(path, mine, theirs?.sha.orEmpty())) {
                        both[path] = mine.sha
                        result = result.copy(sent = result.sent + 1)
                    }
                    else -> if (keepBoth(path, mine, theirs, here.files.keys + there.files.keys)) {
                        both[path] = if (theirs.at > mine.at) theirs.sha else mine.sha
                        result = result.copy(copies = result.copies + 1)
                    }
                }
            }
        }
        if (!finished) return null
        val next = Known(account, there.id, both, here.files, asked, answers)
        if (next != known) keep(next)
        return result.copy(waiting = asked.size)
    }

    private fun many(deleted: Int, all: Int) = deleted > 20 && deleted * 4 > all || deleted >= 5 && deleted == all

    /** Whether [path] or a folder above it is one of [these]. */
    private fun within(path: String, these: Set<String>): Boolean =
        these.isNotEmpty() && (path in these || path.indices.any { path[it] == '/' && path.substring(0, it) in these })

    /** Both sides changed the file. The newer one keeps the name; the other one stays next to it and syncs with the next round. */
    private suspend fun keepBoth(path: String, mine: SandboxFile, theirs: SandboxFile, taken: Set<String>): Boolean {
        val theirsWins = theirs.at > mine.at
        val (older, bytes) = if (theirsWins) mine to read(path, mine.sha) else theirs to fetched(path, theirs)
        if (bytes == null) return false
        val dot = path.lastIndexOf('.').takeIf { it > path.lastIndexOf('/') + 1 } ?: path.length
        val copy = generateSequence(1) { it + 1 }.map { path.substring(0, dot) + (if (it == 1) " (other version)" else " (other version $it)") + path.substring(dot) }
            .first { it !in taken && !Files.exists(File(home, it).toPath(), NOFOLLOW_LINKS) }
        if (!write(copy, bytes, older, null)) return false
        return if (theirsWins) receive(path, theirs, mine.sha) else send(path, mine, theirs.sha)
    }

    private suspend fun send(path: String, file: SandboxFile, base: String): Boolean {
        val bytes = read(path, file.sha) ?: return false
        return remote.put(path, bytes, file, base)
    }

    private suspend fun receive(path: String, file: SandboxFile, replaces: String?): Boolean =
        fetched(path, file)?.let { write(path, it, file, replaces) } ?: false

    private suspend fun fetched(path: String, file: SandboxFile): ByteArray? = remote.fetch(path).takeIf { hash(it) == file.sha }

    private fun read(path: String, sha: String): ByteArray? {
        val file = place(path) ?: return null
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) return null
        return Files.readAllBytes(file).takeIf { hash(it) == sha }
    }

    /** Only if the file is still what it was when the round began: [replaces], or nothing. */
    private fun write(path: String, bytes: ByteArray, about: SandboxFile, replaces: String?): Boolean {
        val target = place(path, create = true) ?: return false
        if (replaces == null) { if (Files.exists(target, NOFOLLOW_LINKS)) return false } else if (read(path, replaces) == null) return false
        val part = target.resolveSibling(".noir-" + UUID.randomUUID())
        try {
            Files.write(part, bytes)
            part.toFile().setExecutable(about.run, true)
            Files.setLastModifiedTime(part, FileTime.fromMillis(about.at))
            Files.move(part, target, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(part)
        }
        return true
    }

    private fun removeHere(path: String, sha: String): Boolean =
        read(path, sha) != null && place(path)?.let { file -> Files.deleteIfExists(file).also { if (it) dropEmpty(file.parent) } } == true

    /** A folder goes with its last file. */
    private fun dropEmpty(folder: Path) {
        var at = folder
        while (at != home.toPath() && runCatching { Files.delete(at) }.isSuccess) at = at.parent
    }

    /** The file for [path], or null if a link or another file is in the way, or this system cannot write the name. */
    private fun place(path: String, create: Boolean = false): Path? = try {
        find(path, create)
    } catch (_: InvalidPathException) {
        null
    }

    private fun find(path: String, create: Boolean): Path? {
        if (create) home.mkdirs()
        var at = home.toPath()
        val parts = path.split('/')
        for (part in parts.dropLast(1)) {
            at = at.resolve(part)
            if (create && !Files.exists(at, NOFOLLOW_LINKS)) Files.createDirectory(at)
            if (!Files.isDirectory(at, NOFOLLOW_LINKS)) return null
        }
        return at.resolve(parts.last())
    }

    private class Local(val files: Map<String, SandboxFile>, val leftOut: Set<String>)

    private fun scan(seen: Map<String, SandboxFile>): Local {
        val files = LinkedHashMap<String, SandboxFile>()
        val leftOut = HashSet<String>()
        val root = home.toPath()
        if (!Files.isDirectory(root)) return Local(files, leftOut)
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult =
                if (dir != root && dir.fileName.toString() in NOT_SYNCED) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                val path = root.relativize(file).joinToString("/")
                if (!allowed(path)) return FileVisitResult.CONTINUE
                if (!attrs.isRegularFile || attrs.size() > MAX_BYTES || files.size >= MAX_FILES) {
                    leftOut += path
                    return FileVisitResult.CONTINUE
                }
                val at = attrs.lastModifiedTime().toMillis()
                val run = Files.isExecutable(file)
                val old = seen[path]?.takeIf { it.size == attrs.size() && it.at == at }
                files[path] = SandboxFile(old?.sha ?: hash(Files.readAllBytes(file)), attrs.size(), at, run)
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                leftOut += root.relativize(file).joinToString("/")
                return FileVisitResult.CONTINUE
            }
        })
        return Local(files, leftOut)
    }

    private suspend fun currentCoroutineContextActive() = kotlin.coroutines.coroutineContext.ensureActive()

    companion object {
        const val MAX_BYTES = 64L * 1024 * 1024
        const val MAX_FILES = 20_000

        /** Made for one processor, made again at any time, or logins that belong to one device. The same list as on the server. */
        val NOT_SYNCED = setOf(".cache", "node_modules", "__pycache__", ".venv", "venv", ".npm", ".cargo", ".rustup", ".gradle", ".local", ".tmp",
            ".ssh", ".gnupg", ".aws", ".kube", ".docker", ".netrc", ".git-credentials", ".pypirc", ".npmrc", ".config",
            // These run by themselves on the other side, or remember what was typed.
            ".profile", ".bashrc", ".bash_profile", ".bash_login", ".bash_logout", ".bash_aliases", ".zshrc", ".zshenv", ".zprofile",
            ".zlogin", ".ashrc", ".inputrc", ".gitconfig", ".envrc", ".bash_history", ".ash_history", ".zsh_history", ".python_history", ".node_repl_history", ".lesshst", ".viminfo")

        fun allowed(path: String): Boolean {
            val parts = path.split('/')
            return path.length <= 1000 && parts.size <= 40 && parts.none { part ->
                part.isEmpty() || part == "." || part == ".." || part in NOT_SYNCED || part.startsWith(".noir-") || part.toByteArray().size > 255 ||
                    part.any { it.isISOControl() || it == '\\' }
            }
        }

        fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
