package com.newoether.agora.connectors

import android.app.Application
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The server's engine wrote `connector_calls.json`. The app must send the same and answer the same. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ConnectorCallsTest {
    private val catalogue = ConnectorCatalogue { File("src/main/assets/connectors/$it").readText() }
    private val cases = Json.parseToJsonElement(javaClass.getResource("/connectors/connector_calls.json")!!.readText())

    private class Line(replies: List<JsonElement>) : ConnectorLine {
        private val left = replies.toMutableList()
        val requests = mutableListOf<JsonObject>()

        private fun note(method: String, url: String, headers: Map<String, String>, body: ByteArray?): JsonElement {
            requests += JsonObject(mapOf("method" to JsonPrimitive(method), "url" to JsonPrimitive(url),
                "headers" to JsonObject(headers.toSortedMap().mapValues { JsonPrimitive(it.value) }),
                "body" to (body?.let { JsonPrimitive(it.decodeToString()) } ?: JsonNull)))
            if (method == "WS") return JsonNull
            return left.removeAt(0)  // Fails if the app asks more often than the server.
        }

        override suspend fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray?): ConnectorReply {
            val reply = note(method, url, headers, body)
            return ConnectorReply(reply["status"].text!!.toInt(), reply["body"].text!!.encodeToByteArray(),
                reply["headers"].items.map { it.items[0].text!! to it.items[1].text!! })
        }
        override suspend fun socket(url: String, token: String, message: JsonObject): JsonElement {
            note("WS", url, emptyMap(), message.toString().encodeToByteArray())
            return Json.parseToJsonElement("""{"success":true,"result":{"ok":1}}""")
        }
        override suspend fun mail(message: JsonObject): JsonElement = error("mail")
    }

    @Test fun theAppDoesWhatTheServerDoes() = runBlocking {
        val problems = mutableListOf<String>()
        for ((index, case) in cases["calls"].items.withIndex()) {
            val name = "$index ${case["service"].text} ${case["action"].text}"
            val service = catalogue.service(case["service"].text!!)
            val line = Line(case["replies"].items)
            val entry = case["entry"]
            var call: ConnectorCall? = null
            val result = try {
                call = ConnectorCall.resolve(service, case["action"].text!!, connectorArguments(case["args"]), case["text"].text)
                val mode = ConnectorPermissions().allowed(call.kind, call.area)
                if (case["mode"] != null && mode != case["mode"].text) problems += "$name mode $mode, not ${case["mode"]}"
                if (mode == ConnectorPermissions.OFF) throw wrong(call.refusal().removePrefix("Error: "))
                ConnectorRunner(service, entry["address"].text!!, entry["user"].text!!, entry["secret"].text!!, line, ConnectorSession(),
                    ZoneId.of(cases["zone"].text), Instant.parse(cases["now"].text!!.replace("+00:00", "Z"))) { cases["id"].text!! }
                    .run(call, case["fields"].text)
            } catch (known: ConnectorException) {
                known.message!!
            } catch (failure: RuntimeException) {
                failure.stackTraceToString().take(600)
            }
            if (case["kind"] != null && (call?.kind?.code != case["kind"].text || call?.area != case["area"].text)) {
                problems += "$name ${call?.kind} ${call?.area}, not ${case["kind"]} ${case["area"]}"
            }
            if (result != case["result"].text) problems += "$name result\n   app $result\n   srv ${case["result"].text}"
            val sent = line.requests.map(::comparable)
            val wanted = (case["requests"] as? JsonArray).orEmpty().map(::comparable)
            if (sent != wanted) problems += "$name request\n   app $sent\n   srv $wanted"
        }
        assertTrue(cases["calls"].items.size > 60)
        assertEquals("", problems.joinToString("\n").take(12_000))
    }

    /** Names of headers are the same in every spelling, and so are JSON bodies with other spaces. */
    private fun comparable(request: JsonElement): List<Any?> = listOf(
        request["method"].text, request["url"].text,
        (request["headers"] as JsonObject).map { it.key.lowercase() to it.value.text }.toSet(),
        request["body"].text?.let { parsed(it) ?: it },
    )

    @Test fun everyActionOfEveryServiceCanBeUnderstood() {
        var actions = 0
        for (info in catalogue.services.values) {
            val service = catalogue.service(info.id)
            assertEquals(info.id, info.count, service.ops.size)
            assertEquals(info.id, info.areas.toSet(), service.ops.values.map { it.area }.toSet())
            assertTrue(info.id, info.category in catalogue.categories)
            assertTrue(info.id, service.main.keys.all { it in service.ops })
            service.ops.values.forEach { it.matcher; it.byRules }
            actions += service.ops.size
            val tool = connectorTool(service, info.id, ConnectorPermissions()).function
            assertTrue("${info.id} ${tool.description.length}", tool.description.length in 40..12_000)
        }
        assertTrue("$actions", catalogue.services.size > 140 && actions > 15_000)
    }
}
