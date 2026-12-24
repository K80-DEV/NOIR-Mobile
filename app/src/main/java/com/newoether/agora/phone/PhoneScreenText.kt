package com.newoether.agora.phone

import android.graphics.Rect
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/** What one look at the device found. */
internal data class PhoneView(
    val nodes: List<PhoneNode>,
    /** Where the on-screen keyboard begins, or null while there is none or nobody knows. */
    val keyboardTop: Int? = null,
    /** Owner of [nodes] where the device can tell, which may differ from the app behind a shade. */
    val packageName: String? = null,
)

/** One thing on the screen as a person would name it: a button with its label, a row, a field, a text. */
internal data class PhoneElement(
    val number: Int,
    val node: PhoneNode,
    val role: String,
    val label: String,
    /** What a field holds. */
    val value: String = "",
    /** Words of the developer's own name for it, for buttons without a label. */
    val id: String = "",
    val checked: Boolean? = null,
) {
    val box: Rect get() = node.bounds
    val actionable: Boolean get() = node.clickable || node.longClickable || node.editable || node.checkable

    fun line(keyboardTop: Int?): String = buildString {
        append('#').append(number).append(' ').append(role)
        if (label.isNotEmpty()) append(' ').append(label)
        if (node.editable) append(if (node.password) " (password)" else if (value.isEmpty()) " (empty)" else " = $value")
        checked?.let { append(if (it) ": on" else ": off") }
        if (node.scroll.isNotEmpty() && role == SCROLL) append(" (more: ${node.scroll})")
        if (node.selected && checked == null) append(" [selected]")
        if (node.focused && node.editable) append(" [typing here]")
        if (!node.enabled) append(" [disabled]")
        if (keyboardTop != null && box.top >= keyboardTop) append(" [behind the keyboard]")
    }

    companion object { const val SCROLL = "scroll area" }
}

private const val MAX_ELEMENTS = 160
private const val MAX_TEXT = 14_000
private const val LONG_LABEL = 500

private fun clean(text: String, limit: Int = LONG_LABEL): String =
    text.replace(Regex("\\s*[\\r\\n]+\\s*"), " / ").replace(Regex("\\s+"), " ").trim().let {
        if (it.length > limit) it.take(limit) + "…" else it
    }

/** "btn_send_message" and "btnSendMessage" to "send message". */
private fun idWords(id: String): String = id.substringAfterLast('/').replace(Regex("([a-z0-9])([A-Z])"), "$1 $2")
    .lowercase(Locale.ROOT).split(Regex("[^a-z0-9]+"))
    .filterNot { it.isEmpty() || it in setOf("btn", "button", "iv", "tv", "img", "image", "view", "layout", "container", "id") }
    .joinToString(" ")

private fun role(node: PhoneNode): String = when {
    node.editable -> "field"
    "Switch" in node.role || "Toggle" in node.role -> "switch"
    "CheckBox" in node.role -> "checkbox"
    "Radio" in node.role -> "option"
    "SeekBar" in node.role || "Slider" in node.role -> "slider"
    node.checkable -> "switch"
    "Button" in node.role -> "button"
    node.clickable || node.longClickable -> if ("Tab" in node.role) "tab" else "item"
    node.scroll.isNotEmpty() -> PhoneElement.SCROLL
    "Image" in node.role -> "image"
    else -> "text"
}

/**
 * Turns raw nodes into [PhoneElement]s. Android reports a list row as an unnamed clickable box with
 * loose texts inside, so a row takes the texts it holds as its name, and those are not listed again.
 */
internal fun phoneElements(view: PhoneView, width: Int, height: Int): List<PhoneElement> {
    val nodes = view.nodes
    val children = HashMap<Int, MutableList<Int>>()
    nodes.forEachIndexed { index, node -> if (node.parent in nodes.indices) children.getOrPut(node.parent) { mutableListOf() } += index }
    fun acts(node: PhoneNode) = node.clickable || node.longClickable || node.editable || node.checkable
    fun large(node: PhoneNode) = node.bounds.width().toLong() * node.bounds.height() > width.toLong() * height / 2
    /** Texts under [index], without those that belong to something else that can be used. */
    fun texts(index: Int): List<Int> = children[index].orEmpty().flatMap { child ->
        if (acts(nodes[child])) emptyList()
        else (if (nodes[child].text.isNotBlank()) listOf(child) else emptyList()) + texts(child)
    }
    val named = HashMap<Int, String>()
    val taken = HashSet<Int>()
    nodes.forEachIndexed { index, node ->
        if (!acts(node)) return@forEachIndexed
        val inside = if (node.editable) emptyList() else texts(index)
        val own = if (node.editable) "" else node.text
        if (inside.size > 8 || large(node)) {
            named[index] = clean(own)
            return@forEachIndexed
        }
        val parts = LinkedHashSet<String>()
        (listOf(own, node.description) + inside.map { nodes[it].text }).map { clean(it, 200) }.filter { it.isNotEmpty() }.forEach { part ->
            if (parts.none { part in it }) { parts.removeAll { it in part }; parts += part }
        }
        named[index] = clean(parts.joinToString(" / "))
        taken += inside
    }
    val found = ArrayList<PhoneElement>()
    nodes.forEachIndexed { index, node ->
        if (index in taken || found.size >= MAX_ELEMENTS || node.bounds.isEmpty) return@forEachIndexed
        val kind = role(node)
        val id = idWords(node.id)
        val above = generateSequence(node.parent) { nodes.getOrNull(it)?.parent }.takeWhile { it in nodes.indices }.take(4)
            .firstOrNull { !named[it].isNullOrEmpty() && !large(nodes[it]) }?.let { named[it] }.orEmpty()
        var value = ""
        var label = when {
            node.editable -> {
                value = if (node.text == node.hint) "" else clean(node.text)
                clean(node.hint.ifBlank { node.description }, 120).ifEmpty { id }
            }
            acts(node) -> named[index].orEmpty()
            else -> clean(node.text)
        }
        if (label == value) value = ""
        if (label.isEmpty() && acts(node)) {
            label = when {
                node.checkable && above.isNotEmpty() -> above
                id.isNotEmpty() -> "($id)"
                above.isNotEmpty() -> "(in $above)"
                else -> ""
            }
            // A box over most of the screen without a name only wraps the things that are listed anyway.
            if (label.isEmpty() && children[index].orEmpty().isNotEmpty()) return@forEachIndexed
        }
        if (label.isEmpty() && !acts(node) && kind != PhoneElement.SCROLL) return@forEachIndexed
        if (kind == PhoneElement.SCROLL) label = ""
        val checked = if (node.checkable) node.checked
            else children[index].orEmpty().singleOrNull { nodes[it].checkable }?.takeIf { node.clickable && !nodes[it].clickable }?.let { nodes[it].checked }
        val previous = found.lastOrNull()
        if (previous != null && previous.label == label && previous.role == kind && previous.box == node.bounds) return@forEachIndexed
        found += PhoneElement(found.size + 1, node, kind, label, value, id, checked)
    }
    return found
}

/** The screen as lines for the model. With [find], only what fits those words. */
internal fun phoneScreenText(
    app: String,
    view: PhoneView,
    elements: List<PhoneElement>,
    find: String? = null,
): String = buildString {
    append("App: ").append(app)
    if (view.keyboardTop != null) append(" (keyboard open)")
    val listed = if (find.isNullOrBlank()) elements else elements.filter { score(it, plain(find)) > 0 }
    if (listed.isEmpty()) {
        append(if (find.isNullOrBlank()) "\nNothing readable. Look with screenshot=true." else "\nNothing here fits \"$find\". It may need scrolling.")
        return@buildString
    }
    for ((index, element) in listed.withIndex()) {
        val line = element.line(view.keyboardTop)
        if (length + line.length > MAX_TEXT) {
            append("\n… ${listed.size - index} more. Use find to see them.")
            break
        }
        append('\n').append(line)
    }
    if (find.isNullOrBlank() && elements.count { it.label.isNotEmpty() } < 3) append("\nLittle here is readable. Look with screenshot=true.")
}

private fun plain(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    .replace(Regex("[^\\p{L}\\p{M}\\p{N}]+"), " ").trim()

/** How well [element] fits the [wanted] words: 0 not at all, 100 its very name. */
private fun score(element: PhoneElement, wanted: String): Int {
    // Signs such as "+" have no words in them.
    if (wanted.isEmpty()) return 0
    val label = plain(element.label)
    val parts = element.label.split(" / ").map(::plain)
    return when {
        label == wanted -> 100
        wanted in parts -> 90
        element.id == wanted -> 80
        parts.any { it.startsWith("$wanted ") } -> 70
        " $label ".contains(" $wanted ") -> 60
        plain(element.value) == wanted -> 55
        wanted.length >= 3 && wanted in label -> 40
        wanted.length >= 3 && " ${element.id} ".contains(" $wanted ") -> 30
        else -> 0
    }
}

internal sealed interface PhoneMatch {
    data class One(val element: PhoneElement) : PhoneMatch
    data class Several(val elements: List<PhoneElement>) : PhoneMatch
    data object None : PhoneMatch
}

/** Finds what the model calls [name]. It never guesses between two things that fit equally well. */
internal fun matchPhoneElement(elements: List<PhoneElement>, name: String, field: Boolean = false): PhoneMatch {
    val wanted = plain(name)
    val sign = name.trim()
    val rated = elements.mapNotNull { element ->
        val points = if (wanted.isEmpty()) (if (sign.isNotEmpty() && element.label == sign) 100 else 0) else score(element, wanted)
        if (points == 0 || element.role == PhoneElement.SCROLL) null
        else element to points + (if (field && element.node.editable) 50 else 0) + (if (element.actionable) 5 else 0) - (if (element.node.enabled) 0 else 3)
    }
    val best = rated.maxOfOrNull { it.second } ?: return PhoneMatch.None
    val top = rated.filter { it.second == best }.map { it.first }
    if (top.size == 1) return PhoneMatch.One(top.single())
    // The same thing reported twice, one box inside the other.
    val inner = top.minBy { it.box.width().toLong() * it.box.height() }
    if (top.all { it.box.contains(inner.box) }) return PhoneMatch.One(inner)
    return PhoneMatch.Several(top)
}

/** [shown] was listed to the model earlier; this is the same thing in the present [elements], if it is still there. */
internal fun samePhoneElement(shown: PhoneElement, elements: List<PhoneElement>): PhoneElement? {
    fun distance(other: PhoneElement) = abs(shown.box.centerX() - other.box.centerX()) + abs(shown.box.centerY() - other.box.centerY())
    val alike = elements.filter { it.role == shown.role && it.label == shown.label && it.id == shown.id }
    val nearest = alike.minByOrNull(::distance) ?: return null
    // Things without a name only count as the same in the same place.
    return nearest.takeIf { shown.label.isNotEmpty() && !shown.label.startsWith("(") && alike.size == 1 || distance(it) <= 24 }
}

/** A point on [element] that does not hit another button inside it and is not behind the keyboard. */
internal fun phoneTapPoint(element: PhoneElement, elements: List<PhoneElement>, keyboardTop: Int?): Pair<Int, Int> {
    val box = element.box
    val inner = elements.filter { it !== element && it.actionable && it.box != box && box.contains(it.box) }
    val bottom = minOf(box.bottom, keyboardTop?.takeIf { it > box.top } ?: box.bottom)
    for (y in listOf(4, 2, 6)) for (x in listOf(4, 2, 6, 1, 7)) {
        val px = box.left + box.width() * x / 8
        val py = box.top + (bottom - box.top) * y / 8
        if (inner.none { px >= it.box.left && px < it.box.right && py >= it.box.top && py < it.box.bottom }) return px to py
    }
    return box.centerX() to box.centerY()
}
