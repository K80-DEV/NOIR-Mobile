package com.newoether.agora.viewmodel.work

import com.newoether.agora.automation.isLocalAddress
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** When somebody else looks at the changes before an answer ends. */
@Serializable
enum class SecondLook { OFF, OWN, ALWAYS }

/** A rule of the user for files or for a command: what the AI is told, which command has to pass, or what is not run. */
@Serializable
data class WorkRule(val files: String? = null, val command: String? = null, val tell: String? = null, val require: String? = null, val refuse: String? = null) {
    val isValid: Boolean
        get() = listOfNotNull(files, command, tell, require, refuse).all { it.isNotBlank() && it.length <= 500 } && (files == null) != (command == null) &&
            (refuse == null || command != null) && (require == null || files != null) && (tell ?: require ?: refuse) != null
}

@Serializable
data class WorkOptions(
    val on: Boolean = true,
    /** Hints for habits that large models do not have. */
    val habits: Boolean = true,
    /** Notices everything and tells the AI nothing. */
    val quiet: Boolean = false,
    val review: SecondLook = SecondLook.OWN,
    /** Id of the model for the second look. Null is the one of the chat. */
    val reviewModel: String? = null,
    val rules: List<WorkRule> = emptyList(),
    /** What is turned off in the developer options, see [HarnessPart]. Nothing while those are off. */
    val off: Set<String> = emptySet(),
) {
    /** Whether a second look comes at all, with a model at [address]. */
    fun looksAt(address: String?): Boolean = on && !quiet && (review == SecondLook.ALWAYS || review == SecondLook.OWN && isLocalAddress(address))

    /** Without the developer options every part is on, also if a backup says something else. */
    fun inUse(developer: Boolean): WorkOptions {
        val off = if (developer) off else emptySet()
        return copy(on = HarnessPart.CHECKS.id !in off, habits = true, quiet = HarnessPart.SPEAK.id in off, off = off)
    }

    companion object {
        /** The user's own rules as JSON, the same as on the NOIR server. Null if something in there is wrong. */
        fun rules(text: String): List<WorkRule>? = runCatching { Json.decodeFromString<List<WorkRule>>(text.ifBlank { "[]" }) }.getOrNull()
            ?.takeIf { rules -> rules.size <= 50 && rules.all { it.isValid } }
    }
}

/** A call of a tool as the checks understand it. [kind] is read, search, edit, write, shell or other. */
internal data class WorkCall(
    val kind: String,
    val path: String = "",
    val old: String = "",
    val new: String = "",
    val command: String = "",
    /** The machine. A check on one says nothing about a file on another. */
    val place: String = "",
    val depth: Int? = null,
)

/**
 * An AI that works on files drifts: it changes something after the last test, says that it is done while a check fails, or leaves
 * half a file. Instructions do not stop that, because they cannot see what just happened. So this looks at each step of one turn,
 * says something only when there is a reason, and lets the turn end only once what was changed has been checked.
 *
 * The same as `_Work` on the NOIR server.
 */
internal class WorkChecks(private val options: WorkOptions = WorkOptions(), model: String = "", private val canRun: Boolean = true) {
    private class Known(val what: String, val kinds: List<String>) { var passed: Int? = null; var last: Boolean? = null; var fails = 0; var at = 0 }
    private class Edit(val place: String, val path: String, val old: String, val new: String)
    private data class Place(val place: String, val what: String)

    val strong = WorkRules.strong(model)
    private val habits = options.habits && !strong
    /** Goes up with every change. */
    private var now = 0
    private val changed = LinkedHashMap<Place, Pair<Int, String?>>()
    private val edits = ArrayList<Edit>()
    private val open = LinkedHashMap<Place, MutableMap<String, Int>>()
    private val checks = LinkedHashMap<Place, Known>()
    /** Number of a rule of the user -> when something it is about was changed. */
    private val owed = LinkedHashMap<Int, Int>()
    private val told = HashMap<String, Int>()
    private val saidAt = HashMap<String, Int>()
    private val asked = HashMap<Pair<String, String>, Int>()
    private var holds = 0
    private var reviews = 0
    private var reviewed = 0
    private var single = 0
    private var steps = 0
    private val events = ArrayList<Pair<String, String>>()

    private fun say(out: MutableList<String>, rule: String, text: String, most: Int = 1, pause: Int = 0) {
        if (rule in options.off || (told[rule] ?: 0) >= most || saidAt[rule]?.let { steps - it < pause } == true) return
        told[rule] = (told[rule] ?: 0) + 1
        saidAt[rule] = steps
        events += rule to "tell"
        out += text
    }

    /** Why this call is not run, or null. */
    @Synchronized fun before(call: WorkCall): String? {
        var refused: Pair<String, String>? = null
        if ("wide-search" !in options.off && call.kind == "search" && WorkRules.wide(call.path) && (call.depth ?: 0) == 0) {
            refused = "wide-search" to "Error: not run. ${call.path} is far too much to search. Name a folder of the project."
        }
        if (call.kind == "shell") options.rules.forEachIndexed { at, own ->
            val wanted = own.command ?: return@forEachIndexed
            if (own.refuse != null && (listOf(call.command) + WorkRules.pieces(call.command).map { it.text }).any { WorkRules.like(wanted, it.trim().replace(Regex("\\s+"), " ")) }) {
                refused = "own-${at + 1}" to "Error: not run. A rule of the user for this command: ${own.refuse}"
            }
        }
        val (rule, text) = refused ?: return null
        events += rule to "refuse"
        return text.takeUnless { options.quiet }
    }

    /** One request of the model with calls of these kinds. Lookups one by one cost a request each. */
    @Synchronized fun round(kinds: List<String>) {
        steps++
        single = if (kinds.size == 1 && kinds[0] in LOOKUPS) single + 1 else 0
    }

    /** What the AI should know about this result, mostly nothing. [began] is when a command in the background was started. */
    @Synchronized fun after(call: WorkCall, ok: Boolean = true, code: Int? = null, text: String = "", began: Int? = null): List<String> {
        val out = ArrayList<String>()
        if (call.kind == "edit" || call.kind == "write") {
            if (ok) edited(out, call.place, call.path, call.old, call.new, call.kind == "write")
        } else if (call.kind == "shell") {
            // What was changed while it ran was not checked by it.
            val before = now
            if (began != null) now = minOf(now, began)
            val wrote = WorkRules.written(call.command)
            wrote.forEach { edited(out, call.place, it, "", "", false) }
            if (wrote.isNotEmpty() && habits) {
                say(out, "use-edit-tools", "Change source files with the tools for editing files, not with shell commands. They show what was changed and notice when a place does not fit.", 2, 5)
            }
            if ("output-hints" !in options.off) WorkRules.SIGNS.forEach { if (it.sign.containsMatchIn(text)) say(out, it.rule, it.tell) }
            ran(out, call.place, call.command, code, text)
            now = maxOf(before, now)
        }
        if (single >= 4 && habits) {
            say(out, "one-by-one", "You looked things up one by one. Decide what else you need to read or search, and ask for all of it in one go.", 2, 6)
        }
        return if (options.quiet) emptyList() else out
    }

    /** For [after] of a command in the background. */
    @Synchronized fun moment() = now

    private fun edited(out: MutableList<String>, place: String, path: String, old: String, new: String, whole: Boolean) {
        now++
        val source = WorkRules.source(path)
        changed[Place(place, path)] = now to source
        if (old.isNotEmpty() || new.isNotEmpty()) edits += Edit(place, path, old, new)
        options.rules.forEachIndexed { at, rule ->
            if (rule.files == null || !WorkRules.fileLike(rule.files, path)) return@forEachIndexed
            if (rule.require != null) owed[at] = now
            if (rule.tell != null) say(out, "own-${at + 1}", "A rule of the user for $path: ${rule.tell}")
        }
        if (path.substringAfterLast('.').lowercase() in setOf("md", "rst", "txt", "adoc")) return
        val marks = open.getOrPut(Place(place, path)) { LinkedHashMap() }
        for ((name, mark) in WorkRules.MARKS) {
            if (name == WorkRules.ONLY && (source != "js" && source != "ts" || !WorkRules.TEST_FILE.containsMatchIn(path))) continue
            val count = maxOf(0, (if (whole) 0 else (marks[name] ?: 0) - mark.findAll(old).count()) + mark.findAll(new).count())
            marks[name] = count
            if (count > 0) say(out, "left-over", "$path now has $name. Take it out before you finish.")
        }
        if (source == "ts" && WorkRules.LOOSE.findAll(new).count() > WorkRules.LOOSE.findAll(old).count()) {
            say(out, "loose-types", "This silences the type checker. See whether the type itself can be right, and if not, tell the user why.")
        }
        if (whole) WorkRules.cutOff(path, new)?.let { say(out, "cut-off", "$path looks as if its end is missing: $it. Look at its end and write what is missing.", 5) }
    }

    private fun ran(out: MutableList<String>, place: String, command: String, code: Int?, text: String) {
        options.rules.forEachIndexed { at, rule ->
            if (rule.command != null && rule.tell != null && WorkRules.pieces(command).any { WorkRules.like(rule.command, it.text) }) {
                say(out, "own-${at + 1}", "A rule of the user for this command: ${rule.tell}")
            }
            if (code == 0 && rule.require != null && passes(rule.require, command)) owed.remove(at)
        }
        for (one in WorkRules.ran(command, code, text)) {
            val said = one.passed ?: continue
            val known = checks.getOrPut(Place(place, one.command)) { Known(one.what, one.kinds) }
            known.last = said
            known.at = now
            if (said) { known.passed = now; known.fails = 0 } else if (known.passed != null && one.what != "run" && ++known.fails == 2) {
                say(out, "worse", "`${one.command.take(200)}` passed earlier in this turn and has failed twice since. Find out which of your changes did that before you go on.")
            }
        }
    }

    /** Whether the command that a rule wants is in there, and nothing hides how it ended. */
    private fun passes(wanted: String, command: String): Boolean {
        val pieces = WorkRules.pieces(command)
        return pieces.indices.any { at ->
            (WorkRules.like(wanted, pieces[at].text) || WorkRules.like(wanted, WorkRules.plain(pieces[at].text))) && pieces.subList(at, pieces.size - 1).all { it.after == "&&" }
        }
    }

    /** Kind of source -> files that changed after the last check that says something about them. */
    private fun unchecked(): Map<String, List<String>> = changed.entries.filter { (place, change) ->
        val (at, source) = change
        source != null && checks.none { (where, check) ->
            where.place == place.place && check.last == true && (check.passed ?: -1) >= at && (check.kinds.isEmpty() || source in check.kinds) &&
                (source != "ts" || check.what == "types" || check.kinds.isEmpty())
        }
    }.groupBy({ it.value.second!! }, { it.key.what })

    /** Everything that is open: rule and text. */
    private fun wanting(): List<Pair<String, String>> = buildList {
        if ("left-over" !in options.off) for ((place, marks) in open) for ((name, count) in marks) if (count > 0) add("left-over" to "${place.what} still has $name. Take it out.")
        val worse = checks.entries.filter { it.value.passed != null && it.value.last == false && it.value.what != "run" && "worse" !in options.off }
            .sortedWith(compareBy({ it.value.at }, { it.key.what })).takeLast(3)
        worse.forEach { add("worse" to "`${it.key.what.take(200)}` passed earlier in this turn, and the last time it failed. Fix the cause and run it again.") }
        if (!canRun) return@buildList
        for (at in owed.keys) add("own-${at + 1}" to "A rule of the user: after a change to ${options.rules[at].files}, this has to pass: `${options.rules[at].require}`.")
        if (worse.isEmpty() && "unchecked" !in options.off) for ((source, paths) in unchecked()) {
            val names = paths.takeLast(3).joinToString(", ") + if (paths.size > 3) " and ${paths.size - 3} more" else ""
            add(
                "unchecked" to "Nothing has checked your last change to $names (${WorkRules.NAME[source]}). Run ${WorkRules.HOW[source] ?: "the tests or the build of the project"}, " +
                    "in a call of its own, without a pipe or anything else that hides how it ends.",
            )
        }
    }

    /** What is still open when the AI wants to end its turn: a text for it, or null. The same is asked again only after another change. */
    @Synchronized fun finish(): String? {
        val fresh = wanting().filter { (asked[it] ?: -1) < now }
        if (fresh.isEmpty() || holds >= HOLDS) return null
        holds++
        fresh.forEach { asked[it] = now; events += it.first to "hold" }
        if (options.quiet) return null
        return "[NOIR, not the user: You are about to end your turn, but this is open:\n${fresh.joinToString("\n") { "- " + it.second }}\n" +
            "Do it now. If something of it does not apply here or cannot be done, tell the user that in one sentence, and why. Do not write your answer again.]"
    }

    /** Whether somebody else should look at what was changed. Small things and what was looked at already are not worth it. */
    @Synchronized fun wantsReview(own: Boolean): Boolean {
        val may = when (options.review) { SecondLook.OFF -> false; SecondLook.OWN -> own && (!strong || options.reviewModel != null); SecondLook.ALWAYS -> true }
        val lines = edits.filter { !WorkRules.SKIP.containsMatchIn(it.path) }.sumOf { edit -> listOf(edit.old, edit.new).filter { it.isNotEmpty() }.sumOf { it.lines().size } }
        return may && !options.quiet && reviews < REVIEWS && now > reviewed && lines >= 6
    }

    /** Nobody looks again after this. */
    val reviewsOver: Boolean @Synchronized get() = reviews >= REVIEWS

    @Synchronized fun reviewBegins() { reviews++; reviewed = now }

    /** The edits as text, the newest whole if not all of them fit. */
    @Synchronized fun changes(most: Int = 24_000): String {
        val out = ArrayDeque<String>()
        var room = most
        for (edit in edits.asReversed()) {
            fun lines(mark: String, text: String) = if (text.isEmpty()) emptyList() else text.split('\n').map { mark + it }
            var text = "## ${if (edit.place.isEmpty()) "" else edit.place + ": "}${edit.path}\n" + (lines("-", edit.old) + lines("+", edit.new)).joinToString("\n")
            if (text.length > room) text = text.take(room) + "\n[the rest is left out]"
            out.addFirst(text)
            room -= text.length
            if (room <= 200) { out.addFirst("[earlier changes are left out]"); break }
        }
        return out.joinToString("\n\n")
    }

    /** What was noticed since the last time: rule, and tell, hold or refuse. */
    @Synchronized fun takeEvents(): List<Pair<String, String>> = events.toList().also { events.clear() }

    private companion object {
        /** How often one turn is held for open checks. */
        const val HOLDS = 3
        /** One, and another one each time that something was fixed. */
        const val REVIEWS = 3
        val LOOKUPS = setOf("read", "search")
    }
}
