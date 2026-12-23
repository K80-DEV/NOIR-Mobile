package com.newoether.agora.api.local

import com.newoether.agora.api.local.QualcommLibrary.State
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class QualcommLibraryTest {
    @get:Rule val temp = TemporaryFolder()
    private val folder by lazy { File(temp.root, "qualcomm-npu") }

    /** The first bytes of a library for the main processor of a 64-bit phone. */
    private val arm64 = ByteArray(64).also {
        byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1).copyInto(it)
        it[18] = 0xb7.toByte()
    }

    private fun zip(vararg names: String, content: ByteArray = arm64) = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { zip -> names.forEach { zip.putNextEntry(ZipEntry(it)); zip.write(content) } }
    }.toByteArray()

    private fun read(bytes: ByteArray, official: String = "") =
        QualcommLibrary.read(ByteArrayInputStream(bytes), File(temp.root, "copy.tmp"), official)

    private val names = listOf(
        "libQnnHtp.so", "libQnnSystem.so", "libQnnHtpPrepare.so", "libQnnGpu.so",
        "libQnnHtpV79Skel.so", "libQnnHtpV79Stub.so", "libQnnHtpV81Skel.so", "libQnnHtpV81Stub.so",
    ).map { "jni/arm64-v8a/$it" }.toTypedArray()

    @Test fun `keeps only what this chip needs and protects it`() {
        read(zip(*names, "LICENSE.pdf"))!!.install(folder, "SM8750-AB")
        assertEquals(
            setOf("libQnnHtp.so", "libQnnSystem.so", "libQnnHtpV79Skel.so", "libQnnHtpV79Stub.so", "source.txt"),
            folder.list()!!.toSet(),
        )
        assertEquals("only the folder is left", listOf("copy.tmp", "qualcomm-npu"), temp.root.list()!!.sorted())
        assertFalse(java.nio.file.Files.getPosixFilePermissions(File(folder, "libQnnHtp.so").toPath()).any { "WRITE" in it.name })
    }

    @Test fun `an unknown chip keeps every generation`() {
        read(zip(*names))!!.install(folder, "SM8350")
        assertTrue(File(folder, "libQnnHtpV79Skel.so").isFile && File(folder, "libQnnHtpV81Skel.so").isFile)
        assertFalse(File(folder, "libQnnHtpPrepare.so").exists())
    }

    @Test fun `any file that can work is accepted, but only the known one counts as official`() {
        val bytes = zip(*names)
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertTrue(read(bytes, sha)!!.official)
        val other = read(zip("libQnnHtp.so", "libQnnSystem.so"), sha)!!
        assertFalse(other.official)
        assertEquals(State.NONE, QualcommLibrary.state(folder))
        other.install(folder, "SM8850")
        assertEquals(State.OTHER, QualcommLibrary.state(folder))
        read(bytes, sha)!!.install(folder, "SM8850")
        assertTrue("replaced", File(folder, "libQnnHtpV81Skel.so").isFile)
    }

    @Test fun `refuses only what cannot work`() {
        assertNull(read("<html>Not found</html>".toByteArray()))
        assertNull(read(zip("jni/arm64-v8a/libQnnHtp.so")))
        assertNull(read(zip("jni/x86_64/libQnnHtp.so", "jni/x86_64/libQnnSystem.so")))
        assertNull(read(zip(*names, content = ByteArray(64))))
        assertNull(read(zip(*names, content = ByteArray(4))))
        assertFalse(File(temp.root, "copy.tmp").exists())
    }

    @Test fun `no entry chooses where it is written`() {
        read(zip(*names, "../../libQnnHtpV79Skel.so", "../evil.so"))!!.install(folder, "SM8750")
        assertEquals(listOf("copy.tmp", "qualcomm-npu"), temp.root.list()!!.sorted())
    }

    @Test fun `a failed import keeps the old library`() {
        read(zip(*names))!!.install(folder, "SM8750")
        val broken = read(zip(*names))!!
        broken.file.writeText("gone")
        assertTrue(runCatching { broken.install(folder, "SM8850") }.isFailure)
        assertTrue(File(folder, "libQnnHtpV79Skel.so").isFile)
        assertFalse(File(temp.root, "qualcomm-npu.new").exists())
    }
}
