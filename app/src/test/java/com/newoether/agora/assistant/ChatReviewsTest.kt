package com.newoether.agora.assistant

import com.newoether.agora.data.ConversationSettings
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ChatReviewsTest {
    private val here = mutableMapOf<String, ConversationSettings>()
    private val chats = mutableSetOf("a", "b", "c")
    private val server = mutableMapOf<String, Boolean>()
    private var base = emptySet<String>()
    private val sent = mutableListOf<Set<String>>()
    private var meanwhile: () -> Unit = {}
    private val reviews = ChatReviews({ here.toMap() }, { id, off -> set(id, off) }, { it in chats }, { base }, { base = it }, { 5 })

    private fun set(id: String, off: Boolean) { here[id] = (here[id] ?: ConversationSettings(temperature = 1f)).copy(secondLook = false.takeIf { off }) }
    private fun off() = here.filterValues { it.secondLook == false }.keys

    private fun sync(account: String = "me") = runBlocking {
        reviews.sync(account, mapOf("c" to "C")) { new ->
            sent += new.keys
            new.forEach { (id, value) -> server[id] = (value[0] as JsonPrimitive).content.toBoolean() }
            meanwhile()
            NoirKinds(reviews = server.mapValues { JsonArray(listOf(JsonPrimitive(it.value), JsonPrimitive(5))) })
        }
    }

    @Test fun itGoesBothWaysAndOnlyWhatChangedIsSent() {
        set("a", true)
        set("c", true)
        sync()
        assertEquals(mapOf("a" to true, "C" to true), server)
        server["a"] = false
        server["b"] = true
        sync()
        assertEquals(emptySet<String>(), sent.last())
        assertEquals(setOf("b", "c"), off())
        assertEquals(1f, here.getValue("a").temperature)
        set("b", false)
        sync()
        assertEquals(setOf("b") to false, sent.last() to server["b"])
    }

    @Test fun nothingIsLostOnTheWay() {
        // Changed while the server answers, and a chat that arrives later.
        server["new"] = true
        meanwhile = { set("a", true) }
        sync()
        assertEquals(setOf("a"), off())
        meanwhile = {}
        chats += "new"
        sync()
        assertEquals(setOf("a", "new") to true, off() to server["a"])
        // Deleted here only: on the server it stays as it is.
        chats -= "a"; here -= "a"
        sync()
        assertEquals(true, server["a"])
        assertFalse("a" in sent.last())
        // An older server.
        runBlocking { reviews.sync("me", emptyMap()) { NoirKinds() } }
        assertEquals(setOf("new"), off())
    }
}
