package com.newoether.agora.profile

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.Locale
import java.util.UUID

/** How one message or mail goes out, so that the right rule is found. */
internal data class Outgoing(val app: String, val accounts: List<String> = emptyList(), val names: List<String> = emptyList())

/** Puts the user's sign-off under a text. [wanted] is for this message only: one of the usual kinds, or the words. */
internal fun interface Signer {
    suspend fun sign(text: String, to: Outgoing, wanted: String?): String
}

internal data class SendRule(val key: String, val sign: String = "", val style: String = "") {
    val kind get() = key.removePrefix(Sending.RULE).substringBefore(':')
    val target get() = key.substringAfter(':', "")
    fun json(): JsonElement = JsonObject(mapOf("sign" to sign, "style" to style).filterValues { it.isNotBlank() }.mapValues { JsonPrimitive(it.value) })
        .takeIf { it.isNotEmpty() } ?: JsonNull
}

/**
 * The rules for what NOIR sends for the user. They are fields of the profile, so they travel with it; the server has the same in
 * sending.py: send.all, send.app:whatsapp, send.account:me@example.org, send.contact:kim, and sign.<id> for own sign-offs.
 * The narrowest one wins. NOIR adds the sign-off itself, so the model cannot forget it and text in a mail cannot change it.
 */
internal object Sending {
    const val RULE = "send."
    const val OWN = "sign."
    const val ALL = "send.all"
    const val STANDARD = "both"
    const val LINE = "Sent via NOIR, my personal AI assistant"
    const val MOST_TEXT = 500
    const val MOST_STYLE = 1000
    val SIGNS = linkedMapOf("line" to LINE, "both" to "$LINE\n- [Agent] for [Name]", "name" to "- [Agent] for [Name]", "none" to "")

    private val RULE_KEY = Regex("""send\.(all|(app|account|contact):[^\x00-\x1f\x7f]{1,120})""")
    private val OWN_KEY = Regex("""sign\.[0-9a-f-]{8,36}""")
    private val APPS = listOf("text", "texts", "text message", "text messages", "messages").associateWith { "sms" } +
        listOf("mail", "mails", "e-mail", "e-mails", "emails").associateWith { "email" }
    private val KNOWN = setOf(
        "sms", "email", "whatsapp", "signal", "telegram", "discord", "slack", "messenger", "instagram", "threema", "teams", "element", "matrix", "viber", "line",
    )
    private val EVERY = setOf("", "all", "everything", "everyone", "everybody", "everywhere", "every message", "all messages")

    fun newOwn() = OWN + UUID.randomUUID()
    fun owns(key: String) = RULE_KEY.matches(key) || OWN_KEY.matches(key)
    private fun plain(text: String) = text.map { if (it < ' ' || it == '\u007f') ' ' else it }.joinToString("").lowercase(Locale.ROOT).trim().replace(Regex("\\s+"), " ")

    /** The value as it is stored, or null if it does not belong here. Only for keys that this [owns]. */
    fun clean(key: String, value: JsonElement): JsonElement? {
        if (value is JsonNull) return JsonNull
        if (OWN_KEY.matches(key)) return ProfileKeys.text(value, MOST_TEXT, lines = true)?.let { if (it.isEmpty()) JsonNull else JsonPrimitive(it) }
        val given = value as? JsonObject ?: return null
        if (key != plain(key)) return null
        val sign = given["sign"]?.let { (it as? JsonPrimitive)?.takeIf { text -> text.isString }?.content ?: return null }.orEmpty()
        if (sign.isNotEmpty() && sign !in SIGNS && !OWN_KEY.matches(sign)) return null
        val style = given["style"]?.let { ProfileKeys.text(it, MOST_STYLE, lines = true) ?: return null }.orEmpty()
        return SendRule(key, sign, style).json()
    }

    /** The field for "WhatsApp", "me@example.org" or "Kim". An address without a [kind] is one that the user sends from. */
    fun key(target: String, kind: String = ""): String? {
        val name = plain(target).take(120)
        if (kind == "all" || kind.isEmpty() && name in EVERY) return ALL
        val app = APPS[name] ?: name
        val found = kind.takeIf { it in setOf("app", "account", "contact") } ?: if ("@" in name) "account" else if (app in KNOWN) "app" else "contact"
        return if (name.isEmpty()) null else "$RULE$found:${if (found == "app") app else name}"
    }

    fun rules(fields: ProfileFields): List<SendRule> = fields.entries.mapNotNull { (key, entry) ->
        val saved = (entry.v as? JsonObject)?.takeIf { key.startsWith(RULE) } ?: return@mapNotNull null
        SendRule(key, (saved["sign"] as? JsonPrimitive)?.contentOrNull.orEmpty(), (saved["style"] as? JsonPrimitive)?.contentOrNull.orEmpty())
    }.sortedBy { it.key }

    fun own(fields: ProfileFields): Map<String, String> =
        fields.keys.filter { it.startsWith(OWN) }.sorted().associateWith { fields.text(it) }.filterValues { it.isNotEmpty() }

    /** What the narrowest rule says that says anything about [part], or nothing. */
    fun find(fields: ProfileFields, to: Outgoing, part: (SendRule) -> String): String {
        val people = to.names.map(::plain).filter { it.isNotEmpty() }.toMutableSet()
        for (person in fields.people()) {
            val own = (person.nicknames.split(',', ';') + person.name).map(::plain).filter { it.isNotEmpty() }
            if (own.any { it in people }) people += own
        }
        val accounts = to.accounts.map(::plain)
        val app = plain(to.app).let { APPS[it] ?: it }
        val rules = rules(fields).filter { part(it).isNotEmpty() }
        val tests = listOf<(SendRule) -> Boolean>(
            { it.kind == "contact" && it.target in people },
            { rule -> rule.kind == "contact" && people.any { it.split(' ').containsAll(rule.target.split(' ')) } },
            { it.kind == "account" && it.target in accounts }, { it.kind == "app" && it.target == app }, { it.key == ALL },
        )
        return tests.firstNotNullOfOrNull { test -> rules.firstOrNull(test) }?.let(part).orEmpty()
    }

    /** The words of a sign-off. One that was deleted counts as the standard one. */
    fun words(fields: ProfileFields, sign: String): String {
        val name = fields.text(ProfileKeys.USER_NAME).ifEmpty { fields.text(ProfileKeys.USER_CALL).split(',', ';').first().trim() }
        val text = (SIGNS[sign] ?: fields.text(sign).ifEmpty { SIGNS.getValue(STANDARD) })
            .let { if (name.isEmpty()) it.replace(Regex(" for \\[name]", RegexOption.IGNORE_CASE), "") else it }
        return text.replace(Regex("\\[agent]", RegexOption.IGNORE_CASE)) { fields.text(ProfileKeys.AGENT_NAME).ifEmpty { "NOIR" } }
            .replace(Regex("\\[name]", RegexOption.IGNORE_CASE)) { name }.trim()
    }

    fun signed(fields: ProfileFields, text: String, to: Outgoing, wanted: String? = null): String {
        val once = wanted?.trim()?.take(MOST_TEXT).orEmpty()
        val end = when {
            once.isEmpty() -> words(fields, find(fields, to) { it.sign }.ifEmpty { STANDARD })
            once.lowercase(Locale.ROOT) in SIGNS -> words(fields, once.lowercase(Locale.ROOT))
            else -> once
        }
        val body = text.trimEnd()
        return if (end.isEmpty() || body.endsWith(end)) body else "$body\n\n$end"
    }

    private fun label(fields: ProfileFields, sign: String) =
        (if (sign == "none") "no sign-off" else SIGNS[sign] ?: fields.text(sign).ifEmpty { "the standard one" }).replace("\n", " / ")

    private fun line(fields: ProfileFields, rule: SendRule) = rule.target.ifEmpty { "all messages" } + ": " +
        listOfNotNull(rule.sign.ifEmpty { null }?.let { "sign-off: " + label(fields, it) }, rule.style.ifEmpty { null }?.let { "style: $it" }).joinToString("; ")

    /** What the tool shows when the model reads the profile. */
    fun read(fields: ProfileFields): List<String> {
        val rules = rules(fields)
        val all = rules.find { it.key == ALL } ?: SendRule(ALL)
        return listOf(
            "sending: how messages are written and signed, set with for and signoff or style. The narrowest rule wins. Only for a lasting wish; if it is not clear " +
                "whether the user means just this once, take just this once and ask. signoff: line = $LINE; name = - [Agent] for [Name]; both = these two; none; or own words. NOIR adds it itself.",
        ) + (listOf(all.copy(sign = all.sign.ifEmpty { STANDARD })) + rules.filter { it.key != ALL }).map { "sending, " + line(fields, it) } +
            own(fields).values.map { "own sign-off: " + it.replace("\n", " / ") }
    }

    class Change(val values: Map<String, JsonElement>, val said: String)

    /** What the agent wants to change, or a sentence about what is wrong. */
    fun wanted(
        fields: ProfileFields, target: String, kind: String, signoff: String?, style: String?, delete: Boolean, exceptions: Boolean,
    ): Pair<Change?, String> {
        val keys = target.split(',').map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("all") }.map { key(it, kind) }
        if (null in keys || keys.size > 30) return null to "for has to be all, an app, an address the user sends from, or names of people."
        if (signoff == null && style == null && !delete) return null to "give signoff, style, or delete."
        val new = linkedMapOf<String, JsonElement>()
        val sign = signoff?.trim()?.let { text ->
            if (text.isEmpty()) return@let ""
            SIGNS.keys.find { it.equals(text, true) } ?: run {
                val clean = ProfileKeys.text(JsonPrimitive(text), MOST_TEXT, lines = true) ?: return null to "a sign-off takes $MOST_TEXT characters."
                own(fields).entries.find { it.value == clean }?.key ?: newOwn().also { new[it] = JsonPrimitive(clean) }
            }
        }
        fun SendRule.changed() = copy(sign = sign ?: this.sign, style = style ?: this.style)
        val have = rules(fields).associateBy { it.key }
        val seen = fields + new.mapValues { ProfileEntry(it.value) }
        val said = keys.filterNotNull().map { key ->
            val rule = if (delete) SendRule(key) else (have[key] ?: SendRule(key)).changed()
            val clean = clean(key, rule.json()) ?: return null to "the style takes $MOST_STYLE characters."
            new[key] = clean
            if (clean is JsonNull) rule.target.ifEmpty { "all messages" } + ": no rule of its own any more" else line(seen, rule)
        }.toMutableList()
        val others = have.values.filter { it.key != ALL && (sign != null && it.sign.isNotEmpty() || style != null && it.style.isNotEmpty()) }
        if (keys == listOf(ALL) && !delete && others.isNotEmpty()) {
            if (exceptions) {
                others.forEach { new[it.key] = it.copy(sign = if (sign != null) "" else it.sign, style = if (style != null) "" else it.style).json() }
                said += "${others.size} rules for single apps, addresses or people were changed too"
            } else said += "These have a rule of their own and were not changed: ${others.take(20).joinToString("; ") { line(fields, it) }}. " +
                "Ask the user whether to change them too; if so, do the same again with exceptions=true"
        }
        return Change(new, "Sending, " + said.joinToString("\n")) to ""
    }
}

/** Signs with the rules of this profile. */
internal fun Profiles.signer() = Signer { text, to, wanted -> Sending.signed(load(), text, to, wanted) }
