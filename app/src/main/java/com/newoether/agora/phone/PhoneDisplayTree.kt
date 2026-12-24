package com.newoether.agora.phone

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.os.HandlerThread
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import org.json.JSONArray
import org.json.JSONObject

/**
 * Reads the background display's windows from inside the Shizuku UserService through a shell-owned
 * UiAutomation, so background mode needs no accessibility service. The `uiautomator dump` command
 * cannot do this: it only reads the active window, which stays on the phone's own display.
 *
 * Android allows one UiAutomation at a time, so the connection is held only while a display is open
 * and accessibility services keep running alongside it.
 */
internal class PhoneDisplayTree(private val context: Context) {
    private val lock = Any()
    private var automation: UiAutomation? = null
    private var thread: HandlerThread? = null

    private fun connected(): UiAutomation = automation ?: run {
        val connectionType = Class.forName("android.app.IUiAutomationConnection")
        val connection = Class.forName("android.app.UiAutomationConnection").getConstructor().newInstance()
        val created = if (android.os.Build.VERSION.SDK_INT >= 34) {
            UiAutomation::class.java.getConstructor(Context::class.java, connectionType)
                .newInstance(context, connection)
        } else {
            val looper = HandlerThread("AgoraDisplayTree").apply { start() }.also { thread = it }.looper
            UiAutomation::class.java.getConstructor(android.os.Looper::class.java, connectionType)
                .newInstance(looper, connection)
        }
        UiAutomation::class.java.getMethod("connect", Int::class.javaPrimitiveType)
            .invoke(created, UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        // Window lists are empty unless interactive windows are requested.
        created.serviceInfo = created.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
        }
        automation = created
        created
    }

    private fun windows(displayId: Int): List<AccessibilityWindowInfo> {
        val automation = connected()
        if (android.os.Build.VERSION.SDK_INT >= 34) automation.clearCache()
        // The phone's own screen also works below API 30, where windowsOnAllDisplays is missing.
        if (displayId == android.view.Display.DEFAULT_DISPLAY) return automation.windows
        if (android.os.Build.VERSION.SDK_INT >= 30) return automation.windowsOnAllDisplays.get(displayId).orEmpty()
        throw UnsupportedOperationException("Secondary display window trees require Android 11 or newer")
    }

    private fun roots(displayId: Int): List<AccessibilityNodeInfo> = windows(displayId).mapNotNull { it.root }

    /** Package of the top application window, or null while the display is empty. */
    fun foreground(displayId: Int): String? = synchronized(lock) {
        val root = windows(displayId).firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }?.root
            ?: return null
        try { root.packageName?.toString() } finally { root.recycle() }
    }

    /** The display's nodes as JSON; see [decodePhoneNodes]. */
    fun nodes(displayId: Int): String = synchronized(lock) { encodePhoneNodes(collectPhoneNodes(roots(displayId))) }

    /** Nodes, keyboard and owner of what is in front; see [decodePhoneView]. */
    fun view(displayId: Int): String = synchronized(lock) { encodePhoneView(readPhoneView(windows(displayId))) }

    /** Sets text on the focused field; false when no field on the display accepts ACTION_SET_TEXT. */
    fun setText(displayId: Int, text: String): Boolean = synchronized(lock) {
        setTextOnPhoneWindows(windows(displayId), text)
    }

    fun close() = synchronized(lock) {
        automation?.let { value -> runCatching { UiAutomation::class.java.getMethod("disconnect").invoke(value) } }
        automation = null
        thread?.quitSafely()
        thread = null
    }
}

/**
 * Attempts ACTION_SET_TEXT on non-IME windows, trying focused windows first.
 * Returns false when no focused field accepts ACTION_SET_TEXT so privileged callers can fall back.
 */
internal fun setTextOnPhoneWindows(windows: List<AccessibilityWindowInfo>, text: String): Boolean {
    // A keyboard's own search box must never take the text meant for the app.
    val roots = windows.filter { it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        .sortedByDescending { it.isFocused }
        .mapNotNull { it.root }
    try {
        val arguments = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        for (root in roots) {
            val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: continue
            val accepted = try {
                focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
            } finally { focused.recycle() }
            if (accepted) return true
        }
        return false
    } finally { roots.forEach { it.recycle() } }
}

/** Interactive or labelled visible nodes, in traversal order. Recycles every root in [roots]. */
internal fun collectPhoneNodes(roots: List<AccessibilityNodeInfo>): List<PhoneNode> {
    val nodes = ArrayList<PhoneNode>()
    fun visit(node: AccessibilityNodeInfo, depth: Int, parent: Int) {
        if (depth > 64 || nodes.size >= 1000) return
        var around = parent
        if (node.isVisibleToUser && (node.isClickable || node.isLongClickable || node.isEditable ||
                node.isScrollable || node.isFocusable || node.isCheckable || !node.text.isNullOrEmpty() ||
                !node.contentDescription.isNullOrEmpty())) {
            val rect = Rect().also(node::getBoundsInScreen)
            if (!rect.isEmpty) around = nodes.size
            if (!rect.isEmpty) nodes += PhoneNode(
                nodes.size, rect,
                if (node.isPassword) "" else (node.text ?: node.contentDescription)?.toString().orEmpty().take(500),
                node.className?.toString().orEmpty().substringAfterLast('.'),
                node.isEnabled, node.isSelected || node.isChecked, node.isEditable, node.isPassword,
                parent, node.isClickable, node.isLongClickable, node.isCheckable, node.isChecked, node.isFocused, scrollsWhere(node),
                node.viewIdResourceName.orEmpty().substringAfterLast('/').take(80),
                node.contentDescription?.toString().orEmpty().take(500).takeIf { it != node.text?.toString() }.orEmpty(),
                node.hintText?.toString().orEmpty().take(200),
            )
        }
        for (index in 0 until node.childCount) {
            node.getChild(index)?.let { child -> try { visit(child, depth + 1, around) } finally { child.recycle() } }
        }
    }
    try { roots.forEach { visit(it, 0, -1) } } finally { roots.forEach { it.recycle() } }
    return nodes
}

private fun scrollsWhere(node: AccessibilityNodeInfo): String {
    if (!node.isScrollable) return ""
    val actions = node.actionList.orEmpty().map { it.id }
    return listOfNotNull(
        "down".takeIf { AccessibilityNodeInfo.ACTION_SCROLL_FORWARD in actions },
        "up".takeIf { AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD in actions },
    ).joinToString().ifEmpty { "?" }
}

/**
 * What the user has in front of them: the active window with the menus and dialogs of the same app,
 * or an open notification shade. Never a second app beside it, the keyboard or NOIR's own frame.
 */
internal fun readPhoneView(windows: List<AccessibilityWindowInfo>): PhoneView {
    val keyboard = windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        ?.let { window -> Rect().also(window::getBoundsInScreen) }?.takeIf { !it.isEmpty }
    val usable = windows.filter {
        it.type == AccessibilityWindowInfo.TYPE_APPLICATION || it.type == AccessibilityWindowInfo.TYPE_SYSTEM && it.isActive
    }
    val front = usable.firstOrNull { it.isActive } ?: usable.firstOrNull { it.isFocused } ?: usable.firstOrNull()
    val frontRoot = front?.root ?: throw PhoneFailure("ui_tree_unavailable")
    val owner = frontRoot.packageName?.toString()
    val roots = listOf(frontRoot) + usable.filter { it !== front && it.type == front.type }.mapNotNull { it.root }.filter { root ->
        (root.packageName?.toString() == owner).also { if (!it) root.recycle() }
    }
    return PhoneView(collectPhoneNodes(roots), keyboard?.top, owner)
}

internal fun encodePhoneView(view: PhoneView): String = JSONObject().put("n", JSONArray(encodePhoneNodes(view.nodes)))
    .putOpt("k", view.keyboardTop).putOpt("p", view.packageName).toString()

internal fun decodePhoneView(json: String): PhoneView = JSONObject(json).let { value ->
    PhoneView(decodePhoneNodes(value.getJSONArray("n").toString()), if (value.has("k")) value.getInt("k") else null,
        value.optString("p").ifEmpty { null })
}

internal fun encodePhoneNodes(nodes: List<PhoneNode>): String = JSONArray().apply {
    nodes.forEach { node ->
        put(JSONObject()
            .put("i", node.index).put("t", node.text).put("r", node.role)
            .put("b", JSONArray(listOf(node.bounds.left, node.bounds.top, node.bounds.right, node.bounds.bottom)))
            .put("e", node.enabled).put("s", node.selected).put("ed", node.editable).put("p", node.password)
            .put("pa", node.parent).put("c", node.clickable).put("l", node.longClickable).put("ck", node.checkable)
            .put("on", node.checked).put("f", node.focused).put("sc", node.scroll).put("id", node.id)
            .put("d", node.description).put("h", node.hint))
    }
}.toString()

internal fun decodePhoneNodes(json: String): List<PhoneNode> {
    val array = JSONArray(json)
    return (0 until array.length()).map { index ->
        val item = array.getJSONObject(index)
        val b = item.getJSONArray("b")
        PhoneNode(item.getInt("i"), Rect(b.getInt(0), b.getInt(1), b.getInt(2), b.getInt(3)),
            item.getString("t"), item.getString("r"), item.getBoolean("e"), item.getBoolean("s"),
            item.getBoolean("ed"), item.getBoolean("p"),
            item.optInt("pa", -1), item.optBoolean("c"), item.optBoolean("l"), item.optBoolean("ck"), item.optBoolean("on"),
            item.optBoolean("f"), item.optString("sc"), item.optString("id"), item.optString("d"), item.optString("h"))
    }
}
