package com.newoether.agora.profile

import com.newoether.agora.viewmodel.GenerationContext
import com.newoether.agora.api.ToolDefinition
import com.newoether.agora.api.ToolFunction
import com.newoether.agora.api.ToolParameters
import com.newoether.agora.api.ToolProperty
import com.newoether.agora.tool.ToolProvider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Lets the AI read the profile and change it when the user asks. [confirm] is asked before a change in a chat that holds
 * text from outside, because a page or mail could ask for the change instead of the user. It returns null if it is allowed.
 */
internal class ProfileToolProvider(
    private val profiles: Profiles,
    private val confirm: suspend (change: String, ctx: GenerationContext) -> String?,
) : ToolProvider {
    override fun handles(name: String): Boolean = name == NAME

    override fun onlyReads(name: String, arguments: String, ctx: GenerationContext) =
        runCatching { Json.parseToJsonElement(arguments).jsonObject.text("action") ?: "read" }.getOrNull() == "read"

    /** A subagent got its task from another model, not from the user. */
    override fun definitions(ctx: GenerationContext): List<ToolDefinition> = if (ctx.conversationId.isNullOrBlank()) emptyList() else listOf(DEFINITION)

    override suspend fun execute(name: String, arguments: String, ctx: GenerationContext): String {
        val args = runCatching { Json.parseToJsonElement(arguments.ifBlank { "{}" }).jsonObject }.getOrNull() ?: return "Error: the arguments are not valid JSON."
        val fields = profiles.load()
        return when (args.text("action") ?: "read") {
            "read" -> read(fields)
            "undo" -> confirm("Undo the last change", ctx)?.let { return "Error: not saved. $it" }
                ?: if (profiles.undo()) "The last change to the profile is undone." else "There is nothing to undo."
            "set" -> when (val wanted = wanted(fields, args)) {
                is Wanted.Wrong -> "Error: " + wanted.why
                is Wanted.Change -> {
                    confirm(wanted.said, ctx)?.let { return "Error: not saved. $it" }
                    if (profiles.change(wanted.values, undoable = true)) {
                        "Saved. ${wanted.said}\nTell the user in a few words what you saved, and that you can undo it."
                    } else "Error: this is too long, the name is empty, or the profile is full."
                }
            }
            else -> "Error: action must be read, set or undo."
        }
    }

    private fun read(fields: ProfileFields): String {
        val lines = ProfileKeys.LIMITS.keys.mapNotNull { key -> fields.text(key).ifEmpty { null }?.let { "$key: $it" } } +
            fields.people().map { "person: " + it.line() } + Sending.read(fields)
        return (lines + ProfileNote.RULE).joinToString("\n")
    }

    internal sealed interface Wanted {
        data class Change(val values: Map<String, JsonElement>, val said: String) : Wanted {
            constructor(key: String, value: JsonElement, said: String) : this(mapOf(key to value), said)
        }
        data class Wrong(val why: String) : Wanted
    }

    internal fun wanted(fields: ProfileFields, args: JsonObject): Wanted {
        val field = args.text("field").orEmpty()
        val add = (args["add"] as? JsonPrimitive)?.booleanOrNull == true
        if (field == "sending") {
            fun on(key: String) = (args[key] as? JsonPrimitive)?.booleanOrNull == true
            val (change, wrong) = Sending.wanted(
                fields, args.text("for").orEmpty(), args.text("for_kind").orEmpty().lowercase(), args.text("signoff"), args.text("style"), on("delete"), on("exceptions"),
            )
            return change?.let { Wanted.Change(it.values, it.said) } ?: Wanted.Wrong(wrong)
        }
        ProfileKeys.LIMITS[field]?.let { most ->
            val given = args.text("value") ?: return Wanted.Wrong("value has to be text. Empty text clears the field.")
            val old = fields.text(field)
            val value = ProfileKeys.clean(field, JsonPrimitive(if (add && old.isNotEmpty()) "$old\n$given" else given))
                ?: return Wanted.Wrong("this is too long. $field takes $most characters.")
            if (field == ProfileKeys.AGENT_NAME && value is JsonNull) return Wanted.Wrong("the agent needs a name.")
            return Wanted.Change(field, value, "$field: " + ((value as JsonPrimitive).contentOrNull ?: "(empty)"))
        }
        if (field != "person") return Wanted.Wrong("field must be person, sending or one of ${ProfileKeys.LIMITS.keys.joinToString()}.")
        val name = args.text("name")?.trim()?.ifEmpty { null } ?: return Wanted.Wrong("name is missing.")
        val hits = find(fields.people(), name)
        if (hits.size > 1) return Wanted.Wrong("several people fit: ${hits.joinToString { it.line().take(120) }}. Ask the user who is meant.")
        val person = hits.firstOrNull()
        if ((args["delete"] as? JsonPrimitive)?.booleanOrNull == true) {
            return if (person == null) Wanted.Wrong("nobody is called that here.") else Wanted.Change(person.id, JsonNull, "Delete ${person.name}")
        }
        val old = person ?: Person(ProfileKeys.newPerson(), name)
        fun both(before: String, given: String?, between: String) = if (given == null) before else if (add && before.isNotEmpty()) before + between + given else given
        val new = old.copy(
            name = args.text("new_name") ?: old.name, nicknames = both(old.nicknames, args.text("nicknames"), ", "), who = args.text("who") ?: old.who,
            pronouns = args.text("pronouns") ?: old.pronouns, notes = both(old.notes, args.text("notes"), "\n"),
        )
        val value = ProfileKeys.clean(new.id, new.json()) ?: return Wanted.Wrong("something about this person is too long or the name is empty.")
        return Wanted.Change(new.id, value, (if (person == null) "Add " else "Change ") + mapOf(new.id to ProfileEntry(value)).people().single().line())
    }

    /** Names come before nicknames, whole names before parts. */
    private fun find(people: List<Person>, wanted: String): List<Person> {
        val name = wanted.replace(Regex("\\s+"), " ")
        return people.filter { it.name.equals(name, true) }
            .ifEmpty { people.filter { person -> person.nicknames.split(',', ';').any { it.trim().equals(name, true) } } }
            .ifEmpty { people.filter { person -> person.name.split(' ').any { it.equals(name, true) } } }
    }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    internal companion object {
        const val NAME = "profile"
        private val DEFINITION = ToolDefinition(
            function = ToolFunction(
                name = NAME,
                description = "Who the user is, who you are, and the people around the user. Read it before you write in the user's name, and before you change how " +
                    "messages are written or signed (sending). Change it only when the user asks for it or tells you something to keep there.",
                parameters = ToolParameters(
                    properties = mapOf(
                        "action" to ToolProperty("string", "read, set or undo."),
                        "field" to ToolProperty("string", "For set: person, sending, or one of ${ProfileKeys.LIMITS.keys.joinToString()}."),
                        "value" to ToolProperty("string", "For every field but person and sending. Empty clears it."),
                        "name" to ToolProperty("string", "With person: who. Added if nobody is called that."),
                        "new_name" to ToolProperty("string", "With person: the corrected name."),
                        "nicknames" to ToolProperty("string", "With person: other names, separated by commas."),
                        "who" to ToolProperty("string", "Who that is to the user, like sister."),
                        "pronouns" to ToolProperty("string", "Only as the user said it."),
                        "notes" to ToolProperty("string", "Anything else about this person."),
                        "add" to ToolProperty("boolean", "Add to the text instead of replacing it."),
                        "delete" to ToolProperty("boolean", "With person or sending: remove it."),
                        "for" to ToolProperty("string", "With sending: all, an app, an address the user sends from, or names of people."),
                        "signoff" to ToolProperty("string", "With sending: line, both, name, none, or own words."),
                        "style" to ToolProperty("string", "With sending: how to write there."),
                        "exceptions" to ToolProperty("boolean", "With sending for all: also change those with a rule of their own."),
                    ),
                    required = listOf("action"),
                ),
            ),
        )
    }
}
