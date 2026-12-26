package com.newoether.agora.phone

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.util.Xml
import android.view.Display
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser

internal class AndroidPhoneDevice(
    private val context: Context,
    private val mode: String,
    private val privileged: PhonePrivilegedConnection,
) : PhoneDevice {
    private fun accessibility() = PhoneAccessibilityService.instance ?: throw PhoneFailure("permission_lost:accessibility_unavailable")
    private suspend fun command(value: String) = privileged.command(mode, value)
    override suspend fun foreground(): String {
        if (mode == "accessibility") return accessibility().foregroundPackage()
        val output = command("dumpsys activity activities").toString(Charsets.UTF_8)
        return Regex("(?:topResumedActivity|mResumedActivity|ResumedActivity)[^\\n]*? ([a-zA-Z0-9_.]+)/")
            .findAll(output).lastOrNull()?.groupValues?.get(1) ?: throw PhoneFailure("foreground_unknown")
    }
    override suspend fun screenshot(): Bitmap = if (mode == "accessibility") accessibility().capture()
        else command("screencap -p").let {
            BitmapFactory.decodeByteArray(it, 0, it.size) ?: throw PhoneFailure("screenshot_failed")
        }
    override suspend fun nodes(): List<PhoneNode> {
        if (mode == "accessibility") return accessibility().snapshot()
        // Merge dump stderr here only; binary commands keep their stdout separate.
        val command = "trap 'rm -f /data/local/tmp/agora_ui.xml' EXIT; " +
            "rm -f /data/local/tmp/agora_ui.xml && " +
            "(uiautomator dump /data/local/tmp/agora_ui.xml && " +
            "cat /data/local/tmp/agora_ui.xml) 2>&1"
        var dump = ""
        for (attempt in 0..1) {
            dump = try {
                command(command).toString(Charsets.UTF_8)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (error is SecurityException ||
                    error is PhoneFailure && error.code.startsWith("permission_lost:")) throw error
                val detail = error.message ?: error.javaClass.simpleName
                if (attempt == 0 && detail.contains("could not get idle state", ignoreCase = true)) continue
                throw PhoneFailure("ui_tree_unavailable", detail.take(500))
            }
            val start = dump.indexOf("<?xml").takeIf { it >= 0 } ?: dump.indexOf("<hierarchy")
            val end = dump.lastIndexOf("</hierarchy>")
            if (start >= 0 && end >= start) {
                try {
                    return parseNodes(dump.substring(start, end + "</hierarchy>".length))
                } catch (error: Exception) {
                    throw PhoneFailure("ui_tree_unavailable", dump.take(500))
                }
            }
            if (attempt == 0 && dump.contains("could not get idle state", ignoreCase = true)) continue
            throw PhoneFailure("ui_tree_unavailable", dump.take(500))
        }
        throw PhoneFailure("ui_tree_unavailable", dump.take(500))
    }
    override suspend fun view(): PhoneView {
        if (mode == "accessibility") return accessibility().view()
        // The dump command is slow and gives up on moving screens, so it is only the way out.
        return privileged.phoneView(mode) ?: PhoneView(nodes())
    }
    private fun parseNodes(xml: String): List<PhoneNode> {
        val parser = Xml.newPullParser().apply { setInput(xml.reader()) }
        val nodes = ArrayList<PhoneNode>()
        val around = ArrayList<Int>()
        while (parser.eventType != XmlPullParser.END_DOCUMENT && nodes.size < 1000) {
            if (parser.eventType == XmlPullParser.END_TAG && parser.name == "node") around.removeLastOrNull()
            if (parser.eventType == XmlPullParser.START_TAG && parser.name == "node") {
                fun attribute(name: String) = parser.getAttributeValue(null, name).orEmpty()
                fun flag(name: String) = attribute(name) == "true"
                val bounds = Regex("\\[(\\d+),(\\d+)]\\[(\\d+),(\\d+)]").matchEntire(attribute("bounds"))
                val parent = around.lastOrNull() ?: -1
                val before = nodes.size
                val text = attribute("text").ifBlank { attribute("content-desc") }
                if (bounds != null && (text.isNotBlank() || flag("clickable") || flag("focusable") || flag("scrollable"))) {
                    val values = bounds.groupValues.drop(1).map(String::toInt)
                    val password = flag("password")
                    nodes += PhoneNode(nodes.size, Rect(values[0], values[1], values[2], values[3]),
                        if (password) "" else text.take(500), attribute("class").substringAfterLast('.'),
                        flag("enabled"), flag("selected") || flag("checked"), attribute("class").endsWith("EditText"), password,
                        parent, flag("clickable"), flag("long-clickable"), flag("checkable"), flag("checked"), flag("focused"),
                        if (flag("scrollable")) "?" else "", attribute("resource-id").substringAfterLast('/'),
                        attribute("content-desc").take(500).takeIf { it != text }.orEmpty(), attribute("hint").take(200))
                }
                around += if (nodes.size > before) before else parent
            }
            parser.next()
        }
        return nodes
    }
    override suspend fun tap(x: Int, y: Int, durationMs: Long) {
        if (mode == "accessibility") accessibility().gesture(x, y, x, y, durationMs)
        else if (durationMs <= 100) command("input tap $x $y")
        else command("input swipe $x $y $x $y $durationMs")
    }
    override suspend fun swipe(x: Int, y: Int, endX: Int, endY: Int, durationMs: Long) {
        if (mode == "accessibility") accessibility().gesture(x, y, endX, endY, durationMs)
        else command("input swipe $x $y $endX $endY $durationMs")
    }
    override suspend fun type(text: String) {
        val path = phoneInputPath(mode, text)
        if (path == "set_text") return accessibility().setText(text)
        // The field's own SET_TEXT leaves the clipboard alone; keys and paste are the fallbacks.
        if (privileged.phoneSetText(mode, text)) return
        if (path == "clipboard") privileged.paste(mode, text)
        else command("input text ${phoneShellQuote(text.replace(" ", "%s"))}")
    }
    override suspend fun key(key: String) {
        val panel = mapOf("notifications" to "expand-notifications", "quick_settings" to "expand-settings")[key]
        if (panel != null && mode != "accessibility") {
            command("cmd statusbar $panel")
            return
        }
        val code = when (key) {
            "back" -> 4
            "home" -> 3
            "recents" -> 187
            "enter" -> 66
            "notifications", "quick_settings" -> 0
            else -> throw PhoneFailure("invalid_key")
        }
        if (mode == "accessibility") accessibility().globalKey(key) else command("input keyevent $code")
    }
    private fun besideNoir(): Int = if (PhoneBeside.now()) Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT else 0

    override suspend fun launch(packageName: String) {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: throw PhoneFailure("app_unavailable")
        if (mode == "accessibility") withContext(Dispatchers.Main.immediate) {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or besideNoir()))
        } else {
            val component = intent.component?.flattenToString() ?: throw PhoneFailure("app_unavailable")
            command("am start --user current -f 0x${(Intent.FLAG_ACTIVITY_NEW_TASK or besideNoir()).toString(16)} -n ${phoneShellQuote(component)} -a android.intent.action.MAIN -c android.intent.category.LAUNCHER")
        }
    }
    override suspend fun apps(): List<PhoneApp> = withContext(Dispatchers.IO) {
        context.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { PhoneApp(it.activityInfo.packageName, it.loadLabel(context.packageManager).toString()) }
            .distinctBy { it.packageName }.sortedBy { it.label.lowercase() }
    }
    override fun dimensions(): Triple<Int, Int, Int> {
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            ?: throw PhoneFailure("display_unavailable")
        val point = android.graphics.Point().also(display::getRealSize)
        return Triple(point.x, point.y, display.rotation)
    }
}
