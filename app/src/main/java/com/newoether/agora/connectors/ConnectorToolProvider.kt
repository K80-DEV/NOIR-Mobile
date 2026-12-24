package com.newoether.agora.connectors

import com.newoether.agora.api.ToolDefinition
import com.newoether.agora.api.ToolFunction
import com.newoether.agora.api.ToolParameters
import com.newoether.agora.api.ToolProperty
import com.newoether.agora.tool.ToolExecutionResult
import com.newoether.agora.tool.ToolPresentationMetadata
import com.newoether.agora.tool.ToolProvider
import com.newoether.agora.viewmodel.GenerationContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Offers the tools of the services that the user connected, and nothing for the others. */
internal class ConnectorToolProvider(private val connectors: Connectors) : ToolProvider {
    override fun handles(name: String) = name in OWNER

    override fun definitions(ctx: GenerationContext): List<ToolDefinition> =
        TOOLS.filterKeys { connectors.active(it) != null }.values.flatten()

    override fun presentationMetadata(name: String, arguments: String?): ToolPresentationMetadata? =
        OWNER[name]?.let { ToolPresentationMetadata(it.title) }

    override suspend fun execute(name: String, arguments: String, ctx: GenerationContext): String =
        executeOneShotResult(name, arguments, ctx).text

    override suspend fun executeOneShotResult(name: String, arguments: String, ctx: GenerationContext): ToolExecutionResult = try {
        val input = Json.parseToJsonElement(arguments.ifBlank { "{}" }) as? JsonObject ?: JsonObject(emptyMap())
        ToolExecutionResult(connectors.tools.run(name, input))
    } catch (known: ConnectorException) {
        ToolExecutionResult(known.message.orEmpty(), isError = true)
    } catch (_: SerializationException) {
        ToolExecutionResult("Error: the arguments are not valid JSON.", isError = true)
    }

    internal companion object {
        private fun tool(name: String, description: String, vararg fields: Pair<String, String>, optional: Set<String> = emptySet()) = ToolDefinition(
            function = ToolFunction(
                name = name,
                description = description,
                parameters = ToolParameters(
                    properties = fields.associate { (key, text) -> key to ToolProperty(if (key == "max") "integer" else "string", text) },
                    required = fields.map { it.first } - optional,
                ),
            ),
        )

        private val max = setOf("max")

        val TOOLS: Map<Connector, List<ToolDefinition>> = mapOf(
            Connector.GITHUB to listOf(
                tool("github_repos", "List the user's GitHub repositories, most recently updated first.", "max" to "1 to 50, default 30", optional = max),
                tool("github_notifications", "List the user's unread GitHub notifications.", "max" to "1 to 50, default 30", optional = max),
                tool("github_runs", "List the latest GitHub Actions runs of a repository and how they ended.", "owner" to "Owner of the repository", "repo" to "Name of the repository"),
            ),
            Connector.GOOGLE to listOf(
                tool("gmail_search", "Search the user's Gmail. Returns ids for gmail_read.", "query" to "Gmail search, such as from:anna subject:invoice newer_than:7d", "max" to "1 to 20, default 5", optional = max),
                tool("gmail_read", "Read one Gmail message.", "id" to "Id from gmail_search"),
                tool("calendar_today", "List today's events in the user's Google Calendar."),
                tool("drive_list", "List files in the user's Google Drive, most recently changed first.", "query" to "Optional part of the name", optional = setOf("query")),
            ),
            Connector.MICROSOFT to listOf(
                tool("outlook_search", "Search the user's Outlook mail. Returns ids for outlook_read.", "query" to "Search, such as from:anna subject:invoice", "max" to "1 to 20, default 5", optional = max),
                tool("outlook_read", "Read one Outlook message.", "id" to "The complete id from outlook_search"),
                tool("ms_calendar_today", "List today's events in the user's Outlook calendar."),
                tool("onedrive_list", "List the main folder of the user's OneDrive.", "query" to "Optional part of the name", optional = setOf("query")),
            ),
            Connector.HOME_ASSISTANT to listOf(
                tool("ha_states", "List devices and sensors in the user's Home Assistant with their state.", "filter" to "Optional part of the id or name, such as light. or kitchen", optional = setOf("filter")),
                tool("ha_state", "One Home Assistant entity with all its details.", "entity_id" to "Such as light.kitchen, from ha_states"),
            ),
            Connector.NEXTCLOUD to listOf(
                tool("nextcloud_list", "List a folder in the user's Nextcloud.", "path" to "Folder. Leave it out for the main folder.", optional = setOf("path")),
                tool("nextcloud_read", "Read a text file from the user's Nextcloud.", "path" to "Path of the file, such as Notes/todo.md"),
            ),
            Connector.OPNSENSE to listOf(
                tool("opnsense_status", "Version of the user's OPNsense firewall and whether updates are waiting."),
                tool("opnsense_services", "List the services on the user's OPNsense firewall and whether they run."),
            ),
        )

        private val OWNER: Map<String, Connector> = TOOLS.flatMap { (connector, tools) -> tools.map { it.function.name to connector } }.toMap()
    }
}
