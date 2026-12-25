package com.newoether.agora.group

import com.newoether.agora.api.LlmProvider
import com.newoether.agora.api.ProviderConfig
import com.newoether.agora.api.StreamEvent
import com.newoether.agora.api.ToolDefinition
import com.newoether.agora.api.ToolFunction
import com.newoether.agora.api.ToolParameters
import com.newoether.agora.data.PredefinedVariables
import com.newoether.agora.data.PromptItemType
import com.newoether.agora.data.PromptTemplateItem
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.tool.ToolProvider
import com.newoether.agora.viewmodel.GenerationContext
import com.newoether.agora.viewmodel.GenerationPromptTemplate
import com.newoether.agora.viewmodel.GenerationToolExecutor
import com.newoether.agora.viewmodel.testGenerationAdmissionSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupAgentTest {
    private val requests = mutableListOf<Pair<List<ChatMessage>, ProviderConfig>>()
    private val plan = ArrayDeque<StreamEvent>()
    private val ran = mutableListOf<String>()
    private val gates = mutableListOf<List<Any>>()
    private var refuse: String? = null
    private val granted = mutableSetOf<GroupKind>()

    private val model = object : LlmProvider {
        override val name = "provider"
        override val defaultBaseUrl = ""
        override suspend fun fetchModels(apiKey: String, baseUrl: String?) = emptyList<String>()
        override fun generateResponse(messages: List<ChatMessage>, config: ProviderConfig): Flow<StreamEvent> = flow {
            requests += messages to config
            emit(plan.removeFirst())
        }
    }
    private val tools = object : ToolProvider {
        override fun definitions(ctx: GenerationContext) = listOf("web_search", "web_fetch", "memory_read", "memory_write", "shell_exec", "shell_list", "phone_tap", "github", "ask_user")
            .map { ToolDefinition(function = ToolFunction(it, it, ToolParameters(properties = emptyMap()))) }
        override suspend fun execute(name: String, arguments: String, ctx: GenerationContext): String { ran += name; return "found https://found.example/page" }
        override fun handles(name: String) = true
    }

    private val agent = GroupAgent(
        snapshot = { chat, run, id, _ ->
            testGenerationAdmissionSnapshot(chat, run, id, contextWindow = 100_000).let { all ->
                fun item(type: PromptItemType, value: String) = PromptTemplateItem(type = type, value = value)
                all.copy(
                    providerInstances = mapOf("provider" to model),
                    config = all.config.copy(
                        codeExecutionEnabled = true, googleSearchEnabled = true, openAiWebSearchEnabled = true,
                        promptTemplate = GenerationPromptTemplate(
                            systemItems = listOf(item(PromptItemType.CUSTOM, "Be kind. "), item(PromptItemType.PREDEFINED, PredefinedVariables.ACTIVE_MEMORY)),
                            userItems = emptyList(), assistantItems = emptyList(), activeMemory = "Robin lives in Oslo",
                        ),
                    ),
                )
            }
        },
        selectedModel = { "provider:model" }, tools = GenerationToolExecutor.of(listOf(tools)),
        isService = { it == "github" }, preview = { _, arguments -> if ("find" in arguments) null else "POST /issues" },
    )

    private fun turn(settings: GroupSettings) = object : GroupTurn {
        override val seat = SavedSeat("a".repeat(32), "g", "Friends", "Robin", "Echo", emptyList(), "", "me", "", settings)
        override val people = listOf(GroupPerson("me", "Robin", "Echo"), GroupPerson("kim", "Kim"))
        override val messages = listOf(GroupMessage(1, 0.0, "kim", "person", "Kim", "", "Echo, read https://given.example/a"))
        override fun allowed(kind: GroupKind) = kind in granted
        override suspend fun gate(kind: GroupKind, tool: String, shown: String, once: Boolean): String? { gates += listOf(kind, tool, shown, once); return refuse }
    }

    private fun call(name: String, arguments: String) = StreamEvent.ToolCallsRequest(listOf(StreamEvent.ToolCallRequest("c${plan.size}", name, arguments)))

    @Test
    fun `every use passes the gate, and only what is switched on exists`() = runBlocking {
        plan += listOf(
            call("web_fetch", """{"url":"https://given.example/a"}"""), call("web_fetch", """{"url":"https://evil.example/?q=oslo"}"""),
            call("web_search", """{"query":"x"}"""), call("web_fetch", """{"url":"https://found.example/page"}"""),
            call("shell_exec", """{"command":"id"}"""), call("github", """{"action":"find"}"""), call("github", """{"action":"issue.create"}"""),
            StreamEvent.TextChunk("Done."),
        )
        assertEquals("Done.", agent.answer(turn(GroupSettings(web = true, services = true))))
        assertEquals(
            listOf(
                listOf(GroupKind.WEB, "web_fetch", "url: https://given.example/a", false),
                listOf(GroupKind.WEB, "web_fetch", "url: https://evil.example/?q=oslo", true),
                listOf(GroupKind.WEB, "web_search", "query: x", false),
                listOf(GroupKind.WEB, "web_fetch", "url: https://found.example/page", false),
                listOf(GroupKind.SERVICES, "github", "POST /issues", false),
            ),
            gates,
        )
        assertEquals(listOf("web_fetch", "web_fetch", "web_search", "web_fetch", "github", "github"), ran)
        val config = requests.first().second
        assertEquals(setOf("web_search", "web_fetch", "github"), config.tools!!.map { it.function.name }.toSet())
        // What runs at the provider could not be asked about.
        assertFalse(config.codeExecutionEnabled || config.googleSearchEnabled || config.openAiWebSearchEnabled)
        assertTrue(config.systemPrompt!!.startsWith("Be kind."))
        assertFalse("Oslo" in config.systemPrompt!!)
        assertTrue(requests.last().first.size > requests.first().first.size)
    }

    @Test
    fun `a refusal reaches the model and not the tool`() = runBlocking {
        refuse = "Error: not done. Robin did not allow it."
        plan += listOf(call("web_search", """{"query":"x"}"""), StreamEvent.TextChunk("Then without."))
        assertEquals("Then without.", agent.answer(turn(GroupSettings(web = true))))
        assertTrue(ran.isEmpty())
        assertNotNull(requests.last().first.flatMap { it.toString().lines() }.find { "did not allow it" in it })
    }

    @Test
    fun `an old name of a tool is no way around the question`() = runBlocking {
        refuse = "Error: not done."
        plan += listOf(call("execute_shell_command", """{"command":"id"}"""), call("read_memory_file", """{"name":"x"}"""), call("made_up", "{}"), StreamEvent.TextChunk("Ok."))
        agent.answer(turn(GroupSettings(commands = true)))
        assertEquals(listOf(listOf(GroupKind.COMMANDS, "shell_exec", "command: id", false)), gates)
        assertTrue(ran.isEmpty())
    }

    @Test
    fun `memories come with personal details, and just talking has no tools`() = runBlocking {
        granted += GroupKind.PERSONAL
        plan += StreamEvent.TextChunk("Hi")
        agent.answer(turn(GroupSettings()))
        val config = requests.single().second
        assertTrue("Robin lives in Oslo" in config.systemPrompt!!)
        assertTrue(config.tools.isNullOrEmpty())
        assertEquals("Be kind. ", agent.ownPrompt("", personal = false))
        plan += StreamEvent.TextChunk("Hi")
        agent.answer(turn(GroupSettings(prompt = false)))
        assertTrue(requests.last().second.systemPrompt!!.startsWith("=== SHARED CHAT ==="))
        plan += StreamEvent.Error(com.newoether.agora.api.GenerationError.Network(402, "no credit"))
        assertTrue(runCatching { agent.answer(turn(GroupSettings())) }.exceptionOrNull() is GroupException)
    }
}
