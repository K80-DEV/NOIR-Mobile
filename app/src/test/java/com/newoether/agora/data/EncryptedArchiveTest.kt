package com.newoether.agora.data

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class EncryptedArchiveTest {
    private val folder = Files.createTempDirectory("noir-encrypted").toFile()
    private val block = EncryptedArchive.BLOCK_BYTES
    private val sealed = block + EncryptedArchive.TAG_BYTES

    @After fun clean() {
        folder.deleteRecursively()
    }

    private fun seal(plain: ByteArray, password: String = PASSWORD, finish: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        EncryptingOutputStream(out, password).apply {
            var at = 0
            for (size in generateSequence(1) { it * 3 + 1 }) {      // pieces of every size
                if (at >= plain.size) break
                val count = minOf(size, plain.size - at)
                write(plain, at, count)
                at += count
            }
            if (finish) finish()
        }
        return out.toByteArray()
    }

    private fun <T> open(bytes: ByteArray, password: String? = PASSWORD, use: (DecryptingChannel) -> T): T {
        val file = File(folder, "file").apply { writeBytes(bytes) }
        return FileChannel.open(file.toPath(), StandardOpenOption.READ).use { use(DecryptingChannel(it, password)) }
    }

    private fun DecryptingChannel.all(): ByteArray = ByteBuffer.allocate(size().toInt()).also {
        position(0)
        while (it.hasRemaining()) check(read(it) > 0)
        assertEquals(-1, read(ByteBuffer.allocate(1)))
    }.array()

    private fun damaged(bytes: ByteArray) {
        val error = assertThrows(IOException::class.java) { open(bytes) { it.all() } }
        assertFalse(error is BackupPasswordException)
    }

    @Test fun everySizeComesBackAndCanBeReadAnywhere() {
        for (size in listOf(0, 1, block - 1, block, block + 1, 3 * block)) {
            val plain = Random(size).nextBytes(size)
            assertArrayEquals("$size", plain, open(seal(plain)) { it.all() })
        }
        val plain = Random(1).nextBytes(3 * block + 500)
        open(seal(plain)) { channel ->
            repeat(200) {
                val from = Random.nextInt(plain.size)
                val part = ByteBuffer.allocate(minOf(plain.size - from, Random.nextInt(1, block + 10)))
                channel.position(from.toLong())
                assertEquals(part.capacity(), channel.read(part))
                assertArrayEquals(plain.copyOfRange(from, from + part.capacity()), part.array())
            }
        }
    }

    @Test fun onlyTheRightPasswordOpensIt() {
        val bytes = seal("ﬁle é".toByteArray(), "passe\u0301 word")
        assertFalse(assertThrows(BackupPasswordException::class.java) { open(bytes, null) {} }.wrong)
        assertTrue(assertThrows(BackupPasswordException::class.java) { open(bytes, "Passé word") {} }.wrong)
        assertArrayEquals("ﬁle é".toByteArray(), open(bytes, "pass\u00e9 word") { it.all() })     // the same letters, other bytes
        assertFalse(bytes.contentEquals(seal("ﬁle é".toByteArray(), "passe\u0301 word")))
    }

    @Test fun nothingCanBeChangedMovedOrCutOff() {
        val plain = Random(2).nextBytes(3 * block)
        val bytes = seal(plain)
        val head = EncryptedArchive.HEADER_BYTES
        assertEquals(head + 3 * sealed, bytes.size)
        damaged(bytes.clone().also { it[head + sealed + 5] = (it[head + sealed + 5] + 1).toByte() })
        damaged(bytes.copyOf(head + 2 * sealed))                    // the last block is missing
        damaged(bytes.copyOf(bytes.size - 1))
        damaged(bytes.copyOf(head))
        damaged(bytes.copyOf(head - 1))
        damaged(bytes + ByteArray(1))
        damaged(bytes.copyOf(head) + bytes.copyOfRange(head + sealed, head + 2 * sealed) + bytes.copyOfRange(head, head + sealed) +
            bytes.copyOfRange(head + 2 * sealed, bytes.size))       // two blocks swapped
        damaged(seal(plain, finish = false))                        // an export that broke off
        assertTrue(assertThrows(BackupPasswordException::class.java) { open(bytes.clone().also { it[40]++ }) {} }.wrong)
    }

    @Test fun aFileCannotDemandEndlessWork() {
        val bytes = seal(ByteArray(1))
        for ((place, value) in listOf(8 to 2, 9 to 11, 9 to 0, 9 to -1, 10 to 2, 11 to 1, 12 to 1, 12 to -1)) {
            val error = assertThrows(IOException::class.java) { open(bytes.clone().also { it[place] = value.toByte() }) {} }
            assertTrue("$place", "newer version" in error.message.orEmpty())
        }
    }

    /** For checking `scripts/open_backup.py` against a file of the app. */
    @Test fun leavesAFileForTheScript() {
        val target = System.getenv("NOIR_ENCRYPTED_SAMPLE") ?: return
        val plain = Random(3).nextBytes(2 * block + 7)
        File(target).writeBytes(seal(plain, "passé wörd"))
        File("$target.plain").writeBytes(plain)
    }

    private companion object {
        const val PASSWORD = "correct horse battery"
    }
}
