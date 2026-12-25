package com.newoether.agora.data

import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.NonWritableChannelException
import java.nio.channels.SeekableByteChannel
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters

/** The backup is encrypted. [wrong] says whether a password was tried. */
internal class BackupPasswordException(val wrong: Boolean) :
    IOException(if (wrong) "Wrong password" else "This backup needs a password")

/**
 * A backup inside an encrypted envelope that can still be read at any place, which the ZIP inside needs.
 *
 * 64 bytes come first: the name of the format, the cost of the password check, a random salt, and a check
 * that tells a wrong password from a damaged file. Then blocks of 64 KiB, each with AES-256-GCM. The number of
 * a block and whether it is the last one are part of its nonce, so blocks cannot be moved, left out or cut off
 * at the end. The random salt gives every file its own key. `scripts/open_backup.py` reads the same format.
 */
internal object EncryptedArchive {
    const val HEADER_BYTES = 64
    const val BLOCK_BYTES = 64 * 1024
    const val TAG_BYTES = 16
    private const val CHECKED_BYTES = 32
    private const val SALT_BYTES = 16
    private const val PASSES = 3
    private const val MEMORY_KIB = 64 * 1024
    private val MAGIC = "NOIRENC1".toByteArray()

    /** Somebody else may have written the file: it must not be able to use up the phone's memory or hours of time. */
    private const val MOST_PASSES = 10
    private const val MOST_MEMORY_KIB = 128 * 1024

    class Keys(val blocks: SecretKeySpec, val check: ByteArray)

    fun isEncrypted(start: ByteArray): Boolean = start.size >= MAGIC.size && MAGIC.indices.all { start[it] == MAGIC[it] }

    /** Tells without moving [channel]. */
    fun isEncrypted(channel: SeekableByteChannel): Boolean {
        val position = channel.position()
        channel.position(0)
        val start = ByteBuffer.allocate(MAGIC.size)
        while (start.hasRemaining() && channel.read(start) >= 0) Unit
        channel.position(position)
        return !start.hasRemaining() && isEncrypted(start.array())
    }

    fun newHeader(password: String): Pair<ByteArray, Keys> {
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val start = ByteBuffer.allocate(CHECKED_BYTES).put(MAGIC)
            .put(1).put(PASSES.toByte()).put(1).put(0)      // Argon2id, passes, lanes, nothing yet
            .putInt(MEMORY_KIB).put(salt).array()
        val keys = derive(password, start)
        return start + keys.check to keys
    }

    fun openHeader(header: ByteArray, password: String?): Keys {
        if (!isEncrypted(header) || header.size != HEADER_BYTES) throw IOException("Not an encrypted backup")
        if (password == null) throw BackupPasswordException(wrong = false)
        val keys = derive(password, header.copyOf(CHECKED_BYTES))
        if (!MessageDigest.isEqual(keys.check, header.copyOfRange(CHECKED_BYTES, HEADER_BYTES))) {
            throw BackupPasswordException(wrong = true)
        }
        return keys
    }

    private fun derive(password: String, start: ByteArray): Keys {
        val passes = start[9].toInt()
        val memory = ByteBuffer.wrap(start, 12, 4).int
        if (start[8].toInt() != 1 || start[10].toInt() != 1 || start[11].toInt() != 0 ||
            passes !in 1..MOST_PASSES || memory !in 8..MOST_MEMORY_KIB
        ) throw IOException("This backup was encrypted by a newer version of NOIR")
        // The same letters typed on another keyboard can come as other characters.
        val text = Normalizer.normalize(password, Normalizer.Form.NFKC).toByteArray()
        val made = ByteArray(64)
        Argon2BytesGenerator().apply {
            init(
                Argon2Parameters.Builder(Argon2Parameters.ARGON2_id).withVersion(Argon2Parameters.ARGON2_VERSION_13)
                    .withIterations(passes).withMemoryAsKB(memory).withParallelism(1)
                    .withSalt(start.copyOfRange(16, CHECKED_BYTES)).build(),
            )
        }.generateBytes(text, made)
        val check = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(made, 32, 32, "HmacSHA256"))
            doFinal(start)
        }
        return Keys(SecretKeySpec(made, 0, 32, "AES"), check)
    }

    fun cipher(mode: Int, keys: Keys, block: Long, last: Boolean): Cipher {
        val nonce = ByteBuffer.allocate(12).put(ByteArray(3)).putLong(block).put(if (last) 1 else 0).array()
        return Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, keys.blocks, GCMParameterSpec(TAG_BYTES * 8, nonce)) }
    }
}

/** Without [finish] the file counts as damaged, so a backup that broke off is never taken for a whole one. */
internal class EncryptingOutputStream(private val out: OutputStream, password: String) : OutputStream() {
    private val keys: EncryptedArchive.Keys
    private val waiting = ByteArray(EncryptedArchive.BLOCK_BYTES)
    private var filled = 0
    private var block = 0L
    private var finished = false

    init {
        val (header, made) = EncryptedArchive.newHeader(password)
        keys = made
        out.write(header)
    }

    override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        check(!finished)
        var from = offset
        var left = length
        while (left > 0) {
            if (filled == waiting.size) seal(last = false)      // only now it is certain that more follows
            val count = minOf(left, waiting.size - filled)
            System.arraycopy(bytes, from, waiting, filled, count)
            filled += count
            from += count
            left -= count
        }
    }

    private fun seal(last: Boolean) {
        out.write(EncryptedArchive.cipher(Cipher.ENCRYPT_MODE, keys, block++, last).doFinal(waiting, 0, filled))
        filled = 0
    }

    fun finish() {
        if (finished) return
        seal(last = true)
        finished = true
        out.flush()
    }

    /** What is not a whole block yet has to wait. */
    override fun flush() = out.flush()

    override fun close() = out.close()
}

/** Reads the plain content of [source], one block at a time. */
internal class DecryptingChannel(private val source: SeekableByteChannel, password: String?) : SeekableByteChannel {
    private val keys: EncryptedArchive.Keys
    private val blocks: Long
    private val size: Long
    private var position = 0L
    private var loaded = -1L
    private var plain = ByteArray(0)

    init {
        val header = ByteArray(EncryptedArchive.HEADER_BYTES)
        readAt(0, header)
        keys = EncryptedArchive.openHeader(header, password)
        val body = source.size() - EncryptedArchive.HEADER_BYTES
        blocks = (body + SEALED - 1) / SEALED
        size = body - blocks * EncryptedArchive.TAG_BYTES
        if (blocks < 1 || size < (blocks - 1) * EncryptedArchive.BLOCK_BYTES) throw damaged()
        load(blocks - 1)        // shows whether the end is missing
    }

    private fun damaged(cause: Exception? = null) = IOException("This backup is damaged or incomplete", cause)

    private fun readAt(place: Long, target: ByteArray) {
        source.position(place)
        val buffer = ByteBuffer.wrap(target)
        while (buffer.hasRemaining()) if (source.read(buffer) < 0) throw damaged()
    }

    private fun load(block: Long) {
        if (block == loaded) return
        val place = EncryptedArchive.HEADER_BYTES + block * SEALED
        val sealed = ByteArray(minOf(SEALED, source.size() - place).toInt())
        readAt(place, sealed)
        plain = try {
            EncryptedArchive.cipher(Cipher.DECRYPT_MODE, keys, block, block == blocks - 1).doFinal(sealed)
        } catch (wrong: GeneralSecurityException) {
            throw damaged(wrong)
        }
        loaded = block
    }

    override fun read(target: ByteBuffer): Int {
        if (!target.hasRemaining()) return 0
        if (position >= size) return -1
        var total = 0
        while (target.hasRemaining() && position < size) {
            load(position / EncryptedArchive.BLOCK_BYTES)
            val from = (position % EncryptedArchive.BLOCK_BYTES).toInt()
            val count = minOf(target.remaining(), plain.size - from)
            target.put(plain, from, count)
            position += count
            total += count
        }
        return total
    }

    override fun size(): Long = size
    override fun position(): Long = position
    override fun position(newPosition: Long): SeekableByteChannel = apply {
        require(newPosition >= 0)
        position = newPosition
    }
    override fun write(source: ByteBuffer): Int = throw NonWritableChannelException()
    override fun truncate(size: Long): SeekableByteChannel = throw NonWritableChannelException()
    override fun isOpen(): Boolean = source.isOpen
    override fun close() = source.close()

    private companion object {
        const val SEALED = (EncryptedArchive.BLOCK_BYTES + EncryptedArchive.TAG_BYTES).toLong()
    }
}
