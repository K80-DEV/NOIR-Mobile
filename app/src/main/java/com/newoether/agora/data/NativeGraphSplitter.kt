package com.newoether.agora.data

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** A JSON array that is put together from the arrays of many files. */
internal class JsonArrayOutput(private val output: OutputStream) : Closeable {
    private var empty = true

    init {
        output.write('['.code)
    }

    fun startValues() {
        if (!empty) output.write(','.code)
        empty = false
    }

    fun write(bytes: ByteArray, offset: Int, length: Int) = output.write(bytes, offset, length)

    fun end() {
        output.write(']'.code)
        close()
    }

    override fun close() = output.close()
}

/**
 * Copies the values of some arrays of one JSON object, byte for byte. A backup can hold gigabytes of chats, and reading
 * and writing every character of them again took most of the time of an import on a phone.
 *
 * Only what is needed to find the ends of the arrays is checked here. Whoever reads the copies checks the values.
 */
internal class NativeGraphSplitter(private val input: InputStream) {
    private val buffer = ByteArray(BUFFER_BYTES)
    private var position = 0
    private var limit = 0

    /** Reads [input] to its end, which also checks an entry of a backup. */
    fun split(outputs: Map<String, JsonArrayOutput>) {
        expect('{')
        if (peek() == '}'.code) position++ else while (true) {
            val name = name()
            expect(':')
            val output = outputs[name]
            if (output != null) {
                expect('[')
                copyUntilClosed(output)
            } else {
                skipValue()
            }
            when (val next = token()) {
                ','.code -> Unit
                '}'.code -> break
                else -> malformed(next)
            }
        }
        input.readToEnd()
    }

    private fun fill(): Boolean {
        position = 0
        do limit = input.read(buffer, 0, buffer.size) while (limit == 0)
        return limit > 0
    }

    private fun next(): Int {
        if (position == limit && !fill()) throw IOException("The backup has an incomplete chat")
        return buffer[position++].toInt()
    }

    /** The next byte that is not a space, without taking it. */
    private fun peek(): Int = token().also { position-- }

    private fun token(): Int {
        while (true) {
            val byte = next()
            if (byte != ' '.code && byte != '\n'.code && byte != '\r'.code && byte != '\t'.code) return byte
        }
    }

    private fun expect(char: Char) {
        val byte = token()
        if (byte != char.code) malformed(byte)
    }

    private fun malformed(byte: Int): Nothing = throw IOException("The backup has a damaged chat (unexpected ${byte.toChar()})")

    private fun name(): String {
        expect('"')
        val name = StringBuilder()
        while (true) {
            val byte = next()
            if (byte == '"'.code) return name.toString()
            name.append(byte.toChar())
            if (byte == '\\'.code) name.append(next().toChar())
        }
    }

    /** Skips a value of any kind and stops at what follows it. */
    private fun skipValue() {
        when (val first = peek()) {
            '{'.code, '['.code -> {
                position++
                copyUntilClosed(null)
            }
            '"'.code -> name()
            ','.code, '}'.code, ']'.code, ':'.code -> malformed(first)
            else -> {
                do {
                    val byte = next()
                } while (byte > ' '.code && byte != ','.code && byte != '}'.code)
                position--
            }
        }
    }

    /** Copies everything up to the bracket that closes the one before. */
    private fun copyUntilClosed(output: JsonArrayOutput?) {
        val first = peek()
        if (first == ']'.code || first == '}'.code) {
            position++
            return
        }
        output?.startValues()
        var depth = 1
        var inText = false
        var escaped = false
        while (true) {
            if (position == limit && !fill()) throw IOException("The backup has an incomplete chat")
            val start = position
            var at = start
            val end = limit
            while (at < end) {
                val byte = buffer[at++].toInt()
                if (inText) {
                    if (escaped) escaped = false
                    else if (byte == '\\'.code) escaped = true
                    else if (byte == '"'.code) inText = false
                } else if (byte == '"'.code) {
                    inText = true
                } else if (byte == '{'.code || byte == '['.code) {
                    depth++
                } else if ((byte == '}'.code || byte == ']'.code) && --depth == 0) {
                    output?.write(buffer, start, at - 1 - start)
                    position = at
                    return
                }
            }
            output?.write(buffer, start, end - start)
            position = end
        }
    }

    private companion object {
        const val BUFFER_BYTES = 64 * 1024
    }
}
