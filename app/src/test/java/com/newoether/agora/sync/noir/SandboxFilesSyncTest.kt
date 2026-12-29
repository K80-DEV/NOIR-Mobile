package com.newoether.agora.sync.noir

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SandboxFilesSyncTest {
    @get:Rule val folder = TemporaryFolder()
    private val home by lazy { folder.newFolder("home") }
    private val server = Server()
    private val sync by lazy { SandboxFilesSync(home, File(folder.root, "state.json"), server) }

    private class Server : SandboxRemote {
        var id = "first"
        val files = sortedMapOf<String, Pair<String, Long>>()
        override suspend fun list() = SandboxListing(files.mapValues { (_, v) -> about(v) }, id = id)
        override suspend fun fetch(path: String) = files.getValue(path).first.toByteArray()
        override suspend fun put(path: String, bytes: ByteArray, file: SandboxFile, base: String): Boolean {
            if (files[path]?.let { about(it).sha }.orEmpty() != base) return false
            files[path] = String(bytes) to file.at
            return true
        }
        override suspend fun delete(path: String, base: String): Boolean = files[path]?.let { about(it).sha } == base && files.remove(path) != null
        private fun about(v: Pair<String, Long>) = SandboxFile(SandboxFilesSync.hash(v.first.toByteArray()), v.first.length.toLong(), v.second)
    }

    private fun here(path: String, text: String, at: Long = 1_700_000_000_000) =
        File(home, path).apply { parentFile!!.mkdirs(); writeText(text); setLastModified(at) }

    private fun local() = home.walk().filter { it.isFile }.associate { it.relativeTo(home).path to it.readText() }

    private suspend fun round() = requireNotNull(sync.sync("me"))

    @Test
    fun newChangedAndDeletedFilesReachTheOtherSide() = runTest {
        here("work/a.py", "one")
        server.files["b.txt"] = "two" to 1L
        assertEquals(SandboxSyncResult(sent = 1, received = 1), round())
        assertEquals(mapOf("work/a.py" to "one", "b.txt" to "two"), local())
        assertEquals(SandboxSyncResult(), round())
        here("work/a.py", "one more", 1_700_000_100_000)
        server.files["b.txt"] = "two more" to 2L
        round()
        assertEquals("one more", server.files.getValue("work/a.py").first)
        assertEquals("two more", local()["b.txt"])
        for (n in 1..3) here("c$n", "$n")
        round()
        File(home, "c1").delete()
        server.files.remove("c2")
        assertEquals(2, round().deleted)
        assertFalse("c1" in server.files)
        assertFalse("c2" in local())
    }

    @Test
    fun twoChangesKeepBothAndAChangeCountsMoreThanADeletion() = runTest {
        here("a.txt", "start"); here("b.txt", "start"); here("c.txt", "start")
        round()
        here("a.txt", "phone", 1_700_000_100_000)
        server.files["a.txt"] = "server" to 1_700_000_200_000
        File(home, "b.txt").delete()
        server.files["b.txt"] = "changed" to 1_700_000_200_000
        assertEquals(1, round().copies)
        round()
        assertEquals("server", local()["a.txt"])
        assertEquals("phone", local()["a (other version).txt"])
        assertEquals("changed", local()["b.txt"])
        assertEquals(local(), server.files.mapValues { it.value.first })
    }

    @Test
    fun deletingAWholeProjectWorksOnBothSides() = runTest {
        here("keep", "k")
        for (n in 1..60) { here("one/f$n", "$n"); here("two/f$n", "$n") }
        round()
        File(home, "one").deleteRecursively()
        assertEquals(60, round().deleted)
        assertTrue(server.files.keys.none { it.startsWith("one/") })
        server.files.keys.removeAll { it.startsWith("two/") }
        assertEquals(60, round().deleted)
        assertEquals(mapOf("keep" to "k"), local())
        assertEquals(SandboxSyncResult(), round())
        // Also the very last file.
        File(home, "keep").delete()
        round()
        assertTrue(server.files.isEmpty())
    }

    @Test
    fun deletingEverythingWorksButANewSandboxIsFilledAgain() = runTest {
        for (n in 1..5) here("f$n", "$n")
        round()
        // A new server, or one that was reset
        server.files.clear()
        server.id = "second"
        round()
        assertEquals(5, server.files.size)
        // The folder on the phone is gone
        home.deleteRecursively()
        round()
        assertEquals(5, local().size)
        assertEquals(5, server.files.size)
        // Deleted on purpose, here and then there
        home.listFiles()!!.forEach { it.delete() }
        assertEquals(5, round().deleted)
        assertTrue(server.files.isEmpty())
        for (n in 1..5) here("g$n", "$n")
        round()
        server.files.clear()
        assertEquals(5, round().deleted)
        assertTrue(local().isEmpty())
    }

    @Test
    fun linksLoginsAndStrangePathsStayOut() = runTest {
        val outside = folder.newFolder("outside")
        File(outside, "key").writeText("secret")
        Files.createSymbolicLink(File(home, "way").toPath(), outside.toPath())
        Files.createSymbolicLink(File(home, "link").toPath(), File(outside, "key").toPath())
        here(".ssh/id", "secret"); here("node_modules/x", "x"); here("ok", "ok")
        for (bad in listOf("../up", "way/new", ".ssh/id2", "/etc/x", "link", ".bashrc", "work/.profile")) server.files[bad] = "bad" to 1L
        round()
        assertEquals("ok", server.files.getValue("ok").first)
        assertEquals(listOf("key"), outside.list()!!.toList())
        assertEquals("secret", File(outside, "key").readText())
        assertFalse(File(folder.root, "up").exists())
        assertFalse(File(home, ".ssh/id2").exists())
        assertFalse(File(home, ".bashrc").exists() || File(home, "work").exists())
        assertTrue(server.files.values.none { it.first == "secret" })
    }

    @Test
    fun anotherAccountDeletesNothingAndABusySandboxWaits() = runTest {
        here("a", "1"); here("b", "2")
        round()
        server.files.clear()
        server.files["c"] = "3" to 1L
        requireNotNull(sync.sync("other"))
        assertEquals(setOf("a", "b", "c"), local().keys)
        assertEquals(null, SandboxFilesSync(home, File(folder.root, "s2"), server, whileUnused = { false }).sync("me"))
    }

    @Test
    fun manyDeletionsWaitForAnAnswerAndTheRestGoesOn() = runTest {
        val asking = SandboxFilesSync(home, File(folder.root, "state.json"), server, asks = { true })
        here("keep", "k")
        for (n in 1..30) here("one/f$n", "$n")
        asking.sync("me")
        File(home, "one").deleteRecursively()
        here("new", "n")
        assertEquals(SandboxSyncResult(sent = 1, waiting = 30), asking.sync("me"))
        assertEquals(32, server.files.size)
        // Only what was asked about gets the answer.
        asking.answer("me", false)
        assertEquals(30, asking.sync("me")!!.received)
        assertEquals(32, local().size)
        server.files.keys.removeAll { it.startsWith("one/") }
        assertEquals(30, asking.sync("me")!!.waiting)
        assertEquals(32, local().size)
        asking.answer("other", true)
        assertEquals(30, asking.sync("me")!!.waiting)
        asking.answer("me", true)
        assertEquals(30, asking.sync("me")!!.deleted)
        assertEquals(setOf("keep", "new"), local().keys)
        assertFalse(File(home, "one").exists())
        // A few are not many.
        File(home, "new").delete()
        assertEquals(1, asking.sync("me")!!.deleted)
    }

    @Test
    fun aRoundThatEndsEarlyNeverLooksLikeADeletion() = runTest {
        for (n in 1..5) here("f$n", "$n")
        round()
        val short = SandboxFilesSync(home, File(folder.root, "state.json"), server, roundNanos = 0)
        home.deleteRecursively()
        assertTrue(short.sync("me")!!.more)
        // The folder is there again, but only with a part of the files.
        here("f1", "1")
        assertTrue(short.sync("me")!!.more)
        round()
        assertEquals(5, server.files.size)
        assertEquals(5, local().size)
        server.files.clear()
        server.id = "second"
        assertTrue(short.sync("me")!!.more)
        round()
        assertEquals(5, server.files.size)
        assertEquals(5, local().size)
    }

    @Test
    fun aFolderThatCannotBeReadIsNotTakenForDeleted() = runTest {
        here("in/a", "a"); here("in/b", "b"); here("c", "c")
        round()
        File(home, "in").renameTo(File(folder.root, "elsewhere"))
        Files.createSymbolicLink(File(home, "in").toPath(), File(folder.root, "elsewhere").toPath())
        round()
        assertEquals(3, server.files.size)
    }
}
