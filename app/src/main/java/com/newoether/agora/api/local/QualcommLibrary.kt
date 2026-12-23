package com.newoether.agora.api.local

import android.content.Context
import com.newoether.agora.api.hexagonVersion
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * Qualcomm's own library for `.litertlm` models on the Snapdragon NPU. Its license does not fit the GPL, so NOIR does
 * not contain or download it. The user gets the file from Qualcomm and imports it. Any other file works too, after a
 * warning, because it is code that runs inside NOIR.
 */
internal object QualcommLibrary {
    const val LICENSE_URL =
        "https://softwarecenter.qualcomm.com/api/download/software/licenses/ai_model_hub/v1/LICENSE.pdf"
    /** The version that LiteRT 2.5.0 was built with. */
    const val VERSION = "2.53.0"
    const val DOWNLOAD_URL =
        "https://repo1.maven.org/maven2/com/qualcomm/qti/qnn-runtime/$VERSION/qnn-runtime-$VERSION.aar"
    private const val SHA_256 = "19145be81c2a0d9d067a8b9570dbda29686946757f482337cff25fd8126bccb7"

    private const val MAX_BYTES = 1L shl 30
    private const val SOURCE = "source.txt"
    private val REQUIRED = listOf("libQnnHtp.so", "libQnnSystem.so")
    private val NAME = Regex("libQnn[A-Za-z0-9_]+\\.so")
    private val GENERATION = Regex("libQnnHtpV(\\d+)(Skel|Stub)\\.so")

    enum class State { NONE, OFFICIAL, OTHER }

    fun folder(context: Context) = File(context.noBackupFilesDir, "qualcomm-npu")

    fun state(folder: File): State = when {
        !REQUIRED.all { File(folder, it).isFile } -> State.NONE
        runCatching { File(folder, SOURCE).readText() }.getOrNull() == SHA_256 -> State.OFFICIAL
        else -> State.OTHER
    }

    /** A copied file that is not in use yet. */
    class Candidate(val file: File, private val sha256: String, private val officialSha256: String = SHA_256) {
        val official get() = sha256 == officialSha256

        /** Replaces what was imported before, but only once everything is in place. */
        fun install(folder: File, chip: String?) {
            val fresh = File(folder.parentFile, folder.name + ".new")
            fresh.deleteRecursively()
            try {
                if (!fresh.mkdirs()) throw IOException("Could not create ${fresh.name}")
                ZipFile(file).use { zip ->
                    val libraries = libraries(zip)
                    var total = 0L
                    libraries.filterKeys { neededFor(it, hexagonVersion(chip)) }.forEach { (name, entry) ->
                        val target = File(fresh, name)
                        zip.getInputStream(entry).use { total += it.copyLimited(target, MAX_BYTES - total) }
                        // Android refuses to run code that the app could still change.
                        if (!target.setReadOnly()) throw IOException("Could not protect $name")
                    }
                }
                File(fresh, SOURCE).writeText(sha256)
                if (folder.exists() && !folder.deleteRecursively()) throw IOException("Could not replace the old library")
                if (!fresh.renameTo(folder)) throw IOException("Could not store the library")
            } finally {
                fresh.deleteRecursively()
            }
        }
    }

    /** Copies the picked file to [target] and checks that it can work at all. Null if it cannot. */
    fun read(input: InputStream, target: File, officialSha256: String = SHA_256): Candidate? {
        val digest = MessageDigest.getInstance("SHA-256")
        var usable = false
        try {
            input.copyLimited(target, MAX_BYTES, digest)
            usable = try {
                ZipFile(target).use { zip ->
                    val found = libraries(zip)
                    REQUIRED.all { name -> found[name]?.let { zip.getInputStream(it).use(::isArm64) } == true }
                }
            } catch (_: ZipException) {
                false
            }
        } finally {
            if (!usable) target.delete()
        }
        if (!usable) return null
        return Candidate(target, digest.digest().joinToString("") { "%02x".format(it) }, officialSha256)
    }

    /** By name only, so that no entry can choose where it is written. */
    private fun libraries(zip: ZipFile): Map<String, ZipEntry> = zip.entries().asSequence()
        .filter { !it.isDirectory && NAME.matches(it.name.substringAfterLast('/')) }
        .filter { entry -> OTHER_PROCESSORS.none { it in entry.name.split('/') } }
        .associateBy { it.name.substringAfterLast('/') }

    private val OTHER_PROCESSORS = setOf("armeabi-v7a", "x86", "x86_64")

    /** Each generation of the NPU has its own 20 MB. The 90 MB for building models on the phone are never needed. */
    private fun neededFor(name: String, generation: Int?): Boolean {
        if (name in REQUIRED) return true
        val made = GENERATION.matchEntire(name)?.groupValues?.get(1)?.toInt() ?: return false
        return generation == null || made == generation
    }

    private fun isArm64(input: InputStream): Boolean {
        val head = ByteArray(20)
        var read = 0
        while (read < head.size) {
            val count = input.read(head, read, head.size - read)
            if (count < 0) return false
            read += count
        }
        return head[0] == 0x7f.toByte() && String(head, 1, 3, Charsets.US_ASCII) == "ELF" &&
            head[4].toInt() == 2 && head[18] == 0xb7.toByte() && head[19].toInt() == 0
    }

    private fun InputStream.copyLimited(target: File, limit: Long, digest: MessageDigest? = null): Long {
        var total = 0L
        target.outputStream().use { output ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val count = read(buffer)
                if (count < 0) break
                total += count
                if (total > limit) throw IOException("The file is too large")
                digest?.update(buffer, 0, count)
                output.write(buffer, 0, count)
            }
        }
        return total
    }
}
