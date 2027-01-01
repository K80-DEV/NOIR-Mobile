package com.newoether.agora.data

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/**
 * Replaces the whole file at once. If the phone stops NOIR in between, or its storage is full, what was there
 * stays. One writer at a time in a folder.
 */
internal fun File.replaceWith(bytes: ByteArray) {
    // A name of its own, because the name of the file can already be as long as Android allows.
    val next = File(parentFile, ".saving")
    try {
        next.outputStream().use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        Files.move(next.toPath(), toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    } finally {
        next.delete()
    }
}

internal fun File.replaceWith(text: String) = replaceWith(text.toByteArray())
