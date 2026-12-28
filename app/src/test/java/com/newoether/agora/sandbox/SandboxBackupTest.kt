package com.newoether.agora.sandbox

import com.newoether.agora.data.NativeBackupArchive
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.PosixFilePermissions
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SandboxBackupTest {
    @get:Rule val folder = TemporaryFolder()
    private val old by lazy { folder.newFolder("com.newoether.agora", "files") }
    private val new by lazy { folder.newFolder("dev.k80.noir.android", "files") }

    private fun File.put(path: String, text: String, at: Long = 1_700_000_000_000): File = File(this, path).apply {
        parentFile!!.mkdirs()
        writeText(text)
        setLastModified(at)
    }

    private fun link(path: File, target: String) {
        path.parentFile!!.mkdirs()
        Files.createSymbolicLink(path.toPath(), Paths.get(target))
    }

    private fun mode(file: File) = PosixFilePermissions.toString(Files.getPosixFilePermissions(file.toPath()))
    private fun chmod(file: File, mode: String) = Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString(mode))

    /** What PRoot leaves for `ln a b`. */
    private fun hardLink(directory: File, first: String, second: String, text: String, at: Long = 1_700_000_000_000) {
        val content = directory.put(".l2s.${first}0001.0002", text, at)
        val middle = File(directory, ".l2s.${first}0001")
        link(middle, content.path)
        link(File(directory, first), middle.path)
        link(File(directory, second), middle.path)
    }

    private fun backup(from: File, partBytes: Long = 100_000): File {
        val file = File(folder.root, "backup-${Random.nextInt()}.agora")
        ZipArchiveOutputStream(file.outputStream()).use { zip ->
            assertEquals(0, runBlocking { SandboxBackup(from).write(zip, folder.root, partBytes) })
        }
        return file
    }

    private fun restore(file: File, to: File, replace: Boolean) = NativeBackupArchive.open(Files.newByteChannel(file.toPath())).use {
        SandboxBackup(to).stage(it, SandboxBackup.index(it)!!, replace).commit()
    }

    /** Everything below a directory, without following links. */
    private fun listing(root: File): Map<String, String> = Files.walk(root.toPath()).use { paths ->
        paths.filter { it != root.toPath() }.toList().associate { path: Path ->
            root.toPath().relativize(path).toString() to when {
                Files.isSymbolicLink(path) -> "-> " + Files.readSymbolicLink(path)
                Files.isDirectory(path, NOFOLLOW_LINKS) -> "dir ${mode(path.toFile())} ${path.toFile().lastModified()}"
                else -> "${mode(path.toFile())} ${path.toFile().lastModified()} ${path.toFile().readBytes().contentHashCode()}"
            }
        }
    }

    @Test fun everythingArrivesAndHardLinksPointToTheNewPlace() {
        val big = Random(1).nextBytes(350_000)
        old.put("sandbox-home/projects/big.bin", "").writeBytes(big)
        old.put("sandbox-home/${"long/".repeat(40)}Prüfung – 日本.txt", "deep")
        old.put("sandbox-home/empty", "")
        val tool = old.put("sandbox-home/bin/tool", "#!/bin/sh")
        chmod(tool, "rwxr-x---")
        val locked = old.put("sandbox-home/go/mod/read-only.go", "package x")
        chmod(locked, "r--r--r--")
        chmod(locked.parentFile!!, "r-xr-xr-x")
        old.put("alpine-rootfs/bin/busybox", "binary")
        link(File(old, "alpine-rootfs/bin/sh"), "/bin/busybox")
        link(File(old, "alpine-rootfs/etc/gone"), "../nowhere")
        old.put("alpine-rootfs/var/lib/dpkg/info/libc6:arm64.list", "/lib")
        old.put("alpine-rootfs/proc/1/status", "runs")
        old.put("alpine-rootfs/mnt/shared/photo.jpg", "private")
        hardLink(File(old, "alpine-rootfs/usr/lib"), "a", "b", "shared")
        old.put("debian-rootfs/bin/sh", "dash")
        old.put("sandbox-distribution", "debian")
        // PRoot may have used the other name of the same directory.
        val expected = listing(old)

        restore(backup(old), new, replace = false)

        assertArrayEquals(big, File(new, "sandbox-home/projects/big.bin").readBytes())
        val actual = listing(new)
        val missing = setOf("alpine-rootfs/proc/1", "alpine-rootfs/proc/1/status", "alpine-rootfs/mnt/shared/photo.jpg")
        // The top directories are made by the app itself.
        fun Map<String, String>.compared() = filterKeys { it !in missing && '/' in it }.mapValues { it.value.replace(old.path, new.path) }
        assertEquals(expected.compared(), actual.compared())
        assertTrue(missing.none(actual::containsKey))
        assertEquals("shared", File(new, "alpine-rootfs/usr/lib/b").readText())
        assertEquals("debian", File(new, "sandbox-distribution").readText())
        assertFalse(File(new, "sandbox-restore").exists())
        chmod(File(new, "sandbox-home/go/mod"), "rwxr-xr-x")
        chmod(File(old, "sandbox-home/go/mod"), "rwxr-xr-x")
    }

    @Test fun mergeKeepsTheNewerFileAndTheInstalledSystem() {
        old.put("sandbox-home/older.txt", "backup", 1_000_000)
        old.put("sandbox-home/newer.txt", "backup", 9_000_000)
        old.put("sandbox-home/only-backup/x.txt", "backup")
        old.put("sandbox-home/elsewhere/evil.txt", "backup", 9_000_000)
        hardLink(File(old, "sandbox-home/repo"), "one", "two", "backup")
        old.put("alpine-rootfs/etc/version", "backup")
        old.put("ubuntu-rootfs/etc/version", "backup")
        old.put("sandbox-distribution", "ubuntu")
        new.put("sandbox-home/older.txt", "phone", 5_000_000)
        new.put("sandbox-home/newer.txt", "phone", 5_000_000)
        new.put("sandbox-home/only-phone.txt", "phone")
        hardLink(File(new, "sandbox-home/repo"), "one", "three", "phone")
        new.put("alpine-rootfs/etc/version", "phone")
        val outside = folder.newFolder("outside")
        link(File(new, "sandbox-home/elsewhere"), outside.path)

        restore(backup(old), new, replace = false)

        fun home(path: String) = File(new, "sandbox-home/$path").readText()
        assertEquals("phone", home("older.txt"))
        assertEquals("backup", home("newer.txt"))
        assertEquals("backup", home("only-backup/x.txt"))
        assertEquals("phone", home("only-phone.txt"))
        assertEquals("phone", home("repo/one"))
        assertEquals("phone", home("repo/three"))
        assertEquals("backup", home("repo/two"))
        assertEquals("phone", File(new, "alpine-rootfs/etc/version").readText())
        assertEquals("backup", File(new, "ubuntu-rootfs/etc/version").readText())
        assertTrue(outside.list()!!.isEmpty())
        assertFalse("the system in use is still installed", File(new, "sandbox-distribution").exists())
    }

    @Test fun replaceTakesTheBackupAndLeavesOtherSystemsAlone() {
        old.put("sandbox-home/a.txt", "backup", 1_000)
        old.put("debian-rootfs/etc/version", "backup")
        old.put("sandbox-distribution", "debian")
        new.put("sandbox-home/a.txt", "phone")
        new.put("sandbox-home/b.txt", "phone")
        new.put("debian-rootfs/etc/only-phone", "phone")
        new.put("alpine-rootfs/etc/version", "phone")
        restore(backup(old), new, replace = true)
        assertEquals(setOf("a.txt"), File(new, "sandbox-home").list()!!.toSet())
        assertEquals("backup", File(new, "sandbox-home/a.txt").readText())
        assertEquals(setOf("version"), File(new, "debian-rootfs/etc").list()!!.toSet())
        assertEquals("phone", File(new, "alpine-rootfs/etc/version").readText())
        assertEquals("debian", File(new, "sandbox-distribution").readText())
    }

    @Test fun aDamagedBackupChangesNothing() {
        old.put("sandbox-home/a.bin", "").writeBytes(Random(2).nextBytes(300_000))
        new.put("sandbox-home/a.txt", "phone")
        val before = listing(new)
        val file = backup(old)
        java.io.RandomAccessFile(file, "rw").use { it.seek(150_000); it.write(ByteArray(64)) }
        assertThrows(IOException::class.java) { restore(file, new, replace = true) }
        assertEquals(before, listing(new))
    }

    @Test fun anInterruptedReplacementComesBack() {
        new.put("sandbox-restore/old-home/mine.txt", "phone")
        new.put("sandbox-restore/new-home/other.txt", "backup")
        SandboxBackup(new).recover()
        assertEquals("phone", File(new, "sandbox-home/mine.txt").readText())
        assertFalse(File(new, "sandbox-restore").exists())
    }

    @Test fun aChangedBackupIsImportedButNoFileLeavesTheSandbox() {
        val outside = folder.newFolder("outside")
        fun forged(vararg entries: TarArchiveEntry): File = File(folder.root, "forged-${Random.nextInt()}").also { file ->
            ZipArchiveOutputStream(file.outputStream()).use { zip ->
                zip.putArchiveEntry(ZipArchiveEntry("sandbox/home/000.tar"))
                TarArchiveOutputStream(object : java.io.FilterOutputStream(zip) { override fun close() = Unit }).use { tar ->
                    entries.forEach { tar.putArchiveEntry(it); tar.closeArchiveEntry() }
                }
                zip.closeArchiveEntry()
                zip.putArchiveEntry(ZipArchiveEntry("sandbox/index.json"))
                zip.write("""{"trees":[{"name":"home","parts":["sandbox/home/000.tar"]},{"name":"../x","parts":[]}]}""".toByteArray())
                zip.closeArchiveEntry()
            }
        }
        val out = TarArchiveEntry("out", '2'.code.toByte()).apply { linkName = outside.path }
        val fine = TarArchiveEntry("./made/on/a-computer")
        val again = TarArchiveEntry("made/on/same", '1'.code.toByte()).apply { linkName = "./made/on/a-computer" }
        val away = TarArchiveEntry("away", '1'.code.toByte()).apply { linkName = "../../outside/secret" }
        File(outside, "secret").writeText("secret")
        val file = forged(
            fine, again, fine, out,
            TarArchiveEntry("../escaped"), TarArchiveEntry("/etc/escaped", true), TarArchiveEntry("out/escaped"),
            TarArchiveEntry("out/"), away, TarArchiveEntry("pipe", '6'.code.toByte()),
        )
        val staged = NativeBackupArchive.open(Files.newByteChannel(file.toPath())).use {
            SandboxBackup(new).stage(it, SandboxBackup.index(it)!!, replace = true)
        }
        staged.commit()
        assertEquals("only what is dangerous is left out", 6, staged.refused)
        assertEquals(setOf("made", "out"), File(new, "sandbox-home").list()!!.toSet())
        assertEquals(setOf("a-computer", "same"), File(new, "sandbox-home/made/on").list()!!.toSet())
        assertEquals(listOf("secret"), outside.list()!!.toList())
        assertEquals(listOf("sandbox-home"), new.list()!!.toList())
    }
}
