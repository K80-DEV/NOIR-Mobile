package com.newoether.agora.phone

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import com.newoether.agora.api.ToolProperty
import com.newoether.agora.assistant.DeviceActions
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** One thing to do, as the model asks for it. */
internal data class PhoneStep(
    val action: String,
    val target: String = "",
    val text: String? = null,
    val direction: String = "",
    val enter: Boolean = false,
    val seconds: Int = 10,
) {
    companion object {
        const val MOST = 15
        private val ACTIONS = setOf("open", "tap", "long_press", "type", "scroll", "swipe", "turn_on", "turn_off", "wait",
            "back", "home", "recents", "enter", "notifications", "quick_settings")

        fun read(value: JsonElement?): List<PhoneStep> {
            val array = value as? JsonArray ?: throw PhoneFailure("bad_arguments", "steps is a list")
            if (array.isEmpty() || array.size > MOST) throw PhoneFailure("bad_arguments", "Give 1 to $MOST steps.")
            return array.mapIndexed { index, item ->
                val fields = item as? JsonObject ?: throw PhoneFailure("bad_arguments", "Step ${index + 1} is not an object.")
                fun text(key: String) = (fields[key] as? JsonPrimitive)?.contentOrNull
                var action = text("action").orEmpty().trim().lowercase(Locale.ROOT).replace(' ', '_')
                if (action == "key" || action == "press") action = text("target").orEmpty().trim().lowercase(Locale.ROOT).replace(' ', '_')
                val step = PhoneStep(action, text("target").orEmpty().trim(), text("text"), text("direction").orEmpty().lowercase(Locale.ROOT),
                    text("enter") == "true", text("seconds")?.toDoubleOrNull()?.toInt()?.coerceIn(1, 20) ?: 10)
                val problem = when {
                    action !in ACTIONS -> "Unknown action \"$action\". Use one of $ACTIONS."
                    action in setOf("open", "tap", "long_press", "turn_on", "turn_off", "wait") && step.target.isEmpty() -> "$action needs target."
                    action == "type" && step.text == null -> "type needs text."
                    step.direction !in setOf("", "up", "down", "left", "right") -> "direction is up, down, left or right."
                    else -> null
                }
                if (problem != null) throw PhoneFailure("bad_arguments", "Step ${index + 1}: $problem")
                step
            }
        }
    }
}

/**
 * Lets the model name things instead of measuring them: it reads the screen as a short list and
 * hands over several steps at once. Every step waits until the screen rests, finds its target
 * itself, and the first one that does not work ends the list, so nothing is pressed blindly.
 */
internal class PhoneNavigator(
    private val device: PhoneDevice,
    /** Throws once the lease or the run is over. */
    private val fence: () -> Unit,
    /** The same, and it leaves an app that is not allowed. Called before every effect. */
    private val check: suspend () -> Unit,
    private val allowed: (String) -> Boolean,
    private val mark: (kind: String, Rect, Long) -> Unit = { _, _, _ -> },
    /** What the model saw last, for targets given as a number. */
    private val shown: List<PhoneElement> = emptyList(),
) {
    class Look(val app: String, val view: PhoneView, val elements: List<PhoneElement>) {
        fun text(find: String? = null) = phoneScreenText(app, view, elements, find)
    }

    private val started = TimeSource.Monotonic.markNow()
    private var names: Map<String, String>? = null

    suspend fun look(settled: Boolean = false): Look = if (settled) rest(0) else read()

    private suspend fun read(): Look {
        fence()
        val view = device.view()
        val owner = view.packageName ?: device.foreground()
        if (!allowed(owner)) throw PhoneFailure("app_blocked", owner)
        fence()
        val (width, height) = device.dimensions()
        val known = names ?: device.apps().associate { it.packageName to it.label }.also { names = it }
        return Look(known[owner]?.let { "$it ($owner)" } ?: owner, view, phoneElements(view, width, height))
    }

    /** Reads until two looks agree. Screens that never rest, such as a video, end the wait after a while. */
    private suspend fun rest(first: Long = 250): Look {
        delay(first)
        val since = TimeSource.Monotonic.markNow()
        var last: Look? = null
        var failure: PhoneFailure? = null
        for (attempt in 0 until 14) {
            val now = try {
                read()
            } catch (error: PhoneFailure) {
                // Between two windows there is nothing to read for a moment.
                if (error.code != "ui_tree_unavailable" && error.code != "foreground_unknown") throw error
                failure = error
                null
            }
            if (now != null) {
                if (last != null && same(last, now)) return now
                last = now
            }
            if (since.elapsedNow() > 3.seconds) break
            delay(160)
        }
        return last ?: throw failure ?: PhoneFailure("ui_tree_unavailable")
    }

    private fun same(a: Look, b: Look) = a.app == b.app && a.view.keyboardTop == b.view.keyboardTop &&
        a.elements.size == b.elements.size && a.elements.zip(b.elements).all { (x, y) -> x.label == y.label && x.value == y.value && x.box == y.box && x.checked == y.checked }

    /** Runs one step and returns a remark for the model, if there is one. */
    suspend fun run(step: PhoneStep): String? {
        if (started.elapsedNow() > LIMIT) throw PhoneFailure("too_long", "These steps took too long. Go on with fewer at a time.")
        when (step.action) {
            "open" -> return open(step.target)
            "tap" -> press(find(step.target), 60)
            "long_press" -> press(find(step.target), 700)
            "type" -> type(step)
            "scroll" -> return scroll(step)
            "swipe" -> swipe(if (step.target.isEmpty()) null else find(step.target), step.direction.ifEmpty { "left" })
            "turn_on", "turn_off" -> return turn(step.target, step.action == "turn_on")
            "wait" -> try {
                find(step.target, step.seconds)
            } catch (error: PhoneFailure) {
                if (error.code != "several_match") throw error
            }
            else -> { check(); device.key(step.action) }
        }
        return null
    }

    private suspend fun open(name: String): String? {
        val apps = device.apps()
        val rated = apps.map { it to DeviceActions.appMatch(name, it.label, it.packageName) }.filter { it.second > 0 }
        val best = rated.maxOfOrNull { it.second }
            ?: throw PhoneFailure("app_unavailable", "No app called \"$name\". Installed: ${apps.joinToString { it.label }.take(1200)}")
        val app = rated.first { it.second == best }.first
        if (!allowed(app.packageName)) throw PhoneFailure("app_blocked", app.packageName)
        check()
        device.launch(app.packageName)
        for (attempt in 0 until 25) {
            if (runCatching { device.foreground() }.getOrNull() == app.packageName) break
            delay(200)
        }
        val others = rated.map { it.first.label }.distinct() - app.label
        return "Opened ${app.label}." + if (best < DeviceActions.EXACT && others.isNotEmpty()) " Similar: ${others.take(5)}." else ""
    }

    /** Looks for [target] and gives a screen that is still loading some time to show it. */
    private suspend fun find(target: String, seconds: Int = 3, field: Boolean = false): Pair<PhoneElement, Look> {
        val since = TimeSource.Monotonic.markNow()
        var look = rest(0)
        for (attempt in 0..seconds * 3) {
            match(target, look, field)?.let { return it to look }
            if (since.elapsedNow() > seconds.seconds) break
            delay(300)
            look = read()
        }
        val more = if (look.elements.any { it.role == PhoneElement.SCROLL }) " It may need scrolling: scroll with target." else ""
        throw PhoneFailure("not_found", "Nothing here fits \"$target\".$more")
    }

    private fun match(target: String, look: Look, field: Boolean = false): PhoneElement? {
        val listed = shown.firstOrNull { it.number == target.removePrefix("#").toIntOrNull() }
        if (listed != null && target.startsWith("#")) return samePhoneElement(listed, look.elements)
        // A dial pad has keys with numbers for names, so without the # a name counts first.
        if (listed != null && look.elements.none { it.label == target }) return samePhoneElement(listed, look.elements)
        return when (val match = matchPhoneElement(look.elements, target, field)) {
            is PhoneMatch.One -> match.element
            is PhoneMatch.Several -> throw PhoneFailure("several_match", "Several things fit \"$target\": " +
                match.elements.take(8).joinToString("; ") { it.line(null) } + ". Use the number with #.")
            PhoneMatch.None -> null
        }
    }

    private suspend fun press(found: Pair<PhoneElement, Look>, duration: Long) {
        var (element, look) = found
        val top = look.view.keyboardTop
        if (top != null && element.box.top >= top - 8) {
            // The keyboard lies over it. Back only closes the keyboard then.
            check()
            device.key("back")
            look = rest()
            element = samePhoneElement(element, look.elements) ?: throw PhoneFailure("screen_changed", "It was gone after the keyboard closed.")
        }
        if (!element.node.enabled) throw PhoneFailure("disabled", "\"${element.label}\" cannot be used right now.")
        val (x, y) = phoneTapPoint(element, look.elements, look.view.keyboardTop)
        check()
        mark(if (duration > 300) "phone_long_press" else "phone_tap", Rect(x, y, x, y), duration)
        device.tap(x, y, duration)
    }

    private suspend fun type(step: PhoneStep) {
        var look: Look
        if (step.target.isNotEmpty()) {
            val found = find(step.target, field = true)
            if (!found.first.node.focused) press(found, 60)
            look = rest()
        } else look = rest(0)
        if (look.elements.none { it.node.editable && it.node.focused }) {
            // A search bar often is only a button that opens the real field.
            val fields = look.elements.filter { it.node.editable && it.node.enabled }
            val only = fields.singleOrNull() ?: throw PhoneFailure("no_focused_field",
                if (fields.isEmpty()) "There is no text field here." else "Say which field with target: " + fields.joinToString("; ") { it.line(null) })
            press(only to look, 60)
            rest()
        }
        check()
        device.type(checkNotNull(step.text))
        if (step.enter) {
            delay(150)
            check()
            device.key("enter")
        }
    }

    private suspend fun turn(target: String, on: Boolean): String {
        val found = find(target)
        // The name may belong to the row and the switch to the thing beside it.
        val state = found.first.checked?.let { found.first }
            ?: found.second.elements.filter { it.checked != null && it.label == found.first.label }.singleOrNull()
            ?: throw PhoneFailure("not_a_switch", "\"${found.first.label}\" does not say whether it is on. Use tap.")
        val word = if (on) "on" else "off"
        if (state.checked == on) return "${state.label} was already $word."
        press(state to found.second, 60)
        val after = rest()
        val now = samePhoneElement(state, after.elements)?.checked
        return if (now == on) "${state.label} is $word." else "${state.label} was pressed, but it does not show $word yet."
    }

    private suspend fun scroll(step: PhoneStep): String? {
        var look = rest(0)
        val direction = step.direction.ifEmpty { "down" }
        if (step.target.isEmpty()) {
            drag(area(look), direction)
            return null
        }
        for (attempt in 0 until 20) {
            try {
                if (match(step.target, look) != null) return null
            } catch (error: PhoneFailure) {
                if (error.code == "several_match") return null
                throw error
            }
            if (started.elapsedNow() > LIMIT) break
            drag(area(look), direction)
            val next = rest()
            if (same(look, next)) throw PhoneFailure("not_found", "Reached the end without \"${step.target}\".")
            look = next
        }
        throw PhoneFailure("not_found", "\"${step.target}\" did not come up after a lot of scrolling.")
    }

    private suspend fun swipe(found: Pair<PhoneElement, Look>?, direction: String) =
        drag(found?.first?.box ?: area(rest(0)), direction, quick = true)

    /** The largest part that scrolls, without the edges where Android's own gestures start. */
    private fun area(look: Look): Rect {
        val (width, height) = device.dimensions()
        val largest = look.elements.filter { it.role == PhoneElement.SCROLL || it.node.scroll.isNotEmpty() }
            .maxByOrNull { it.box.width().toLong() * it.box.height() }?.box
        return Rect(largest?.left ?: 0, maxOf(largest?.top ?: 0, height / 12), largest?.right ?: width,
            minOf(largest?.bottom ?: height, look.view.keyboardTop ?: height, height - height / 12))
    }

    private suspend fun drag(box: Rect, direction: String, quick: Boolean = false) {
        val near = 0.2f
        fun x(share: Float) = (box.left + box.width() * share).toInt()
        fun y(share: Float) = (box.top + box.height() * share).toInt()
        val (from, to) = when (direction) {
            "up" -> (x(.5f) to y(near)) to (x(.5f) to y(1 - near))
            "left" -> (x(1 - near) to y(.5f)) to (x(near) to y(.5f))
            "right" -> (x(near) to y(.5f)) to (x(1 - near) to y(.5f))
            else -> (x(.5f) to y(1 - near)) to (x(.5f) to y(near))
        }
        val duration = if (quick) 200L else 450L
        check()
        mark("phone_swipe", Rect(from.first, from.second, to.first, to.second), duration)
        device.swipe(from.first, from.second, to.first, to.second, duration)
        delay(duration.milliseconds)
    }

    companion object {
        /** Together with one long last step this stays below the tool's own time limit. */
        val LIMIT = 90.seconds
        const val LIMIT_MS = 150_000L

        val STEP = ToolProperty("object", "One step.", properties = mapOf(
            "action" to ToolProperty("string", "open (app name in target), tap, long_press, type, scroll, swipe, turn_on, turn_off, wait, " +
                "back, home, recents, enter, notifications or quick_settings."),
            "target" to ToolProperty("string", "What to use, by its words on the screen, such as Send, or its number from the last look, such as #12. " +
                "type: the field, if none is active. scroll: what to scroll to. wait: what has to appear."),
            "text" to ToolProperty("string", "type: the text. It replaces what the field holds."),
            "enter" to ToolProperty("boolean", "type: press Enter afterwards, for example to search."),
            "direction" to ToolProperty("string", "scroll and swipe: up, down, left or right. scroll goes down by default."),
            "seconds" to ToolProperty("integer", "wait: how long at most, 1 to 20."),
        ), required = listOf("action"))
    }
}

/** Puts the numbers of the list on a picture, so that a model that sees can say which thing it means. */
internal fun markPhoneElements(source: Bitmap, elements: List<PhoneElement>, width: Int, height: Int): Bitmap {
    val picture = source.copy(Bitmap.Config.ARGB_8888, true) ?: return source
    val canvas = Canvas(picture)
    val x = picture.width.toFloat() / width
    val y = picture.height.toFloat() / height
    val size = picture.width / 38f
    val letters = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = size; isFakeBoldText = true }
    val fill = Paint().apply { color = Color.argb(215, 190, 0, 90) }
    val frame = Paint().apply { color = fill.color; style = Paint.Style.STROKE; strokeWidth = size / 9 }
    elements.filter { it.actionable }.forEach { element ->
        val box = element.box
        canvas.drawRect(box.left * x, box.top * y, box.right * x, box.bottom * y, frame)
        val number = element.number.toString()
        canvas.drawRect(box.left * x, box.top * y, box.left * x + letters.measureText(number) + size / 3, box.top * y + size * 1.15f, fill)
        canvas.drawText(number, box.left * x + size / 6, box.top * y + size * .92f, letters)
    }
    return picture
}
