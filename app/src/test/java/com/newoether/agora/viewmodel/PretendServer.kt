package com.newoether.agora.viewmodel

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * A stand-in for a model server such as Strata or llama.cpp. It has no model. It keeps count of what a real
 * one would have to read again and takes as long. The kinds follow what people reported about real engines.
 */
class PretendServer(private val kind: Kind, private val tells: Boolean = true, private val props: String? = null) : AutoCloseable {
    enum class Kind {
        /** One model across two cards: one request at a time, reuses the common beginning. */
        SPLIT,
        /** One slot on each card, taken in turn, so a chat often lands on the card that does not know it. */
        SLOTS,
        /** Two slots, and the one that knows the chat answers. */
        BEST,
        /** Cannot go back within what it has read. */
        WHOLE,
        /** Reuses nothing as soon as a request has tools. */
        TOOLS,
        /** Forgets the chat as soon as anything else is asked. */
        SMALL,
        NONE,
    }

    private class Slot { val lock = ReentrantLock(); var chats = emptyList<List<String>>() }

    private val slots = List(if (kind == Kind.SLOTS || kind == Kind.BEST) 2 else 1) { Slot() }
    private val turn = AtomicInteger()
    /** Everything that was asked. */
    val asked = java.util.concurrent.CopyOnWriteArrayList<JsonObject>()
    private val workers = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        executor = workers
        createContext("/v1/chat/completions", ::answer)
        createContext("/props") { exchange ->
            exchange.use {
                it.sendResponseHeaders(if (props == null) 404 else 200, 0)
                it.responseBody.write(props.orEmpty().toByteArray())
            }
        }
        start()
    }
    val url = "http://127.0.0.1:${server.address.port}/v1"

    override fun close() { server.stop(0); workers.shutdownNow() }

    private fun slotFor(words: List<String>): Slot {
        val next = slots[turn.incrementAndGet() % slots.size]
        if (kind != Kind.BEST) return next
        return slots.maxBy { it.known(words) }.takeIf { it.known(words) >= 40 } ?: slots.firstOrNull { !it.lock.isLocked } ?: next
    }

    private fun Slot.known(words: List<String>) = chats.maxOfOrNull { chat -> chat.zip(words).takeWhile { (a, b) -> a == b }.size } ?: 0

    private fun answer(exchange: HttpExchange) = exchange.use {
        val body = Json.parseToJsonElement(exchange.requestBody.reader().readText()).jsonObject.also(asked::add)
        val messages = body.getValue("messages").jsonArray.map { it.jsonObject }
        val words = body["tools"]?.toString()?.split(' ', ',').orEmpty() + messages.flatMap(::words) + "<assistant>"
        val slot = slotFor(words)
        slot.lock.withLock {
            val known = when {
                kind == Kind.WHOLE -> slot.chats.filter { words.take(it.size) == it }.maxOfOrNull { it.size } ?: 0
                kind == Kind.NONE || kind == Kind.TOOLS && "tools" in body -> 0
                else -> slot.known(words)
            }
            Thread.sleep((words.size - known) * 1000L / READS)
            val counting = "Count from" in messages.last()["content"].toString()
            val thought = "Let me think about it.".split(' ')
            val text = if (counting) (1..200).map { "$it," } else "It is a list of things and what they cost.".split(' ')
            val said = (thought.map { "reasoning_content" to it } + text.map { "content" to it }).take(body["max_tokens"]?.jsonPrimitive?.int ?: 100)
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0)
            val out = exchange.responseBody
            fun send(data: String) { out.write("data: $data\n\n".toByteArray()); out.flush() }
            said.forEachIndexed { i, (field, word) ->
                if (i > 0) Thread.sleep(2)
                send("""{"choices":[{"index":0,"delta":{"$field":${JsonPrimitive("$word ")}}}]}""")
            }
            slot.chats = (if (kind == Kind.SMALL) emptyList() else slot.chats.takeLast(3)) +
                listOf(words + "<think>" + thought + "</think>" + said.filter { it.first == "content" }.map { it.second })
            send("""{"choices":[{"index":0,"delta":{},"finish_reason":"${if (said.size < thought.size + text.size) "length" else "stop"}"}]}""")
            val cached = if (tells) ""","prompt_tokens_details":{"cached_tokens":$known}""" else ""
            send("""{"choices":[],"usage":{"prompt_tokens":${words.size},"completion_tokens":${said.size},"total_tokens":${words.size + said.size}$cached}}""")
            send("[DONE]")
        }
    }

    private fun words(message: JsonObject): List<String> = buildList {
        add("<${message.getValue("role").jsonPrimitive.content}>")
        message["reasoning_content"]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank)?.let { add("<think>"); addAll(it.trim().split(' ')); add("</think>") }
        val content = message["content"]
        addAll((if (content is JsonPrimitive) content.content else content!!.jsonArray.joinToString(" ") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull ?: it.toString() }).trim().split(' ', '\n'))
    }

    private companion object { const val READS = 6000 }
}
