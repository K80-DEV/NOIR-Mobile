package com.newoether.agora.data.cloud

import com.newoether.agora.data.EncryptedArchive
import java.io.EOFException
import java.io.InputStream

/** Reads a backup once, because providers do not always know the size. Null if it is not encrypted: such a one goes nowhere. */
internal fun encryptedSize(open: () -> InputStream): Long? = open().use { input ->
    val buffer = ByteArray(65536)
    var size = 0L
    // Some providers hand out a few bytes at first, too few to see what it is.
    while (size < 64) {
        val read = input.read(buffer, size.toInt(), buffer.size - size.toInt())
        if (read < 0) break
        size += read
    }
    if (!EncryptedArchive.isEncrypted(buffer.copyOf(size.toInt()))) return null
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        size += read
    }
    size
}

internal fun InputStream.skipExactly(count: Long) {
    var left = count
    while (left > 0) {
        val skipped = skip(left)
        if (skipped > 0) left -= skipped
        else if (read() >= 0) left--
        else throw EOFException("The backup changed while it was sent")
    }
}
