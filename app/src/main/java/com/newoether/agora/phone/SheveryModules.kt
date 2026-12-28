package com.newoether.agora.phone

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.newoether.agora.api.ToolDefinition
import com.newoether.agora.api.ToolFunction
import com.newoether.agora.api.ToolParameters
import com.newoether.agora.api.ToolProperty
import com.newoether.agora.service.AppForegroundTracker
import com.newoether.agora.tool.SessionToolGroup
import com.newoether.agora.tool.ToolProvider
import com.newoether.agora.viewmodel.GenerationContext
import com.newoether.agora.viewmodel.ShellActionDetail
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** A small package of scripts that Shevery runs with the rights of a computer. NOIR only writes it; Shevery asks and installs. */
internal class SheveryModule(val id: String, val name: String, version: String, about: String, val action: String, val service: String, val page: String) {
    val problem = when {
        !Regex("[A-Za-z][A-Za-z0-9._-]{1,63}").matches(id) || ".." in id -> "id needs 2 to 64 letters, digits, dots, hyphens or underscores, and starts with a letter."
        name.isBlank() -> "name is missing."
        listOf(action, service, page).all(String::isBlank) -> "give at least one of action, service or page."
        action.length + service.length + page.length > MOST -> "it is too long (at most $MOST characters)."
        else -> null
    }

    /** In the order the user reads them. */
    val files: Map<String, String> = buildMap {
        if (action.isNotBlank()) put("action.sh", script(action))
        if (service.isNotBlank()) put("service.sh", script(service))
        if (page.isNotBlank()) put("webui/index.html", page)
        put("module.prop", buildString {
            fun line(key: String, value: String) { append(key).append('=').append(value.map { if (it.isISOControl()) ' ' else it }.joinToString("").trim().take(300)).append('\n') }
            line("id", id)
            line("name", name)
            line("version", version.ifBlank { "1.0" })
            // Always higher than that of the module it replaces.
            line("versionCode", (System.currentTimeMillis() / 60_000).toString())
            line("author", "NOIR")
            line("description", about)
            if ("Shizuku" in page) line("usesShellBridge", "true")
        })
    }

    private fun script(text: String) = text.replace("\r\n", "\n").let { if (it.startsWith("#!")) it else "#!/system/bin/sh\n$it" }.trimEnd() + "\n"

    fun write(target: File) = ZipOutputStream(target.outputStream()).use { zip ->
        for ((path, text) in files) {
            zip.putNextEntry(ZipEntry(path))
            zip.write(text.toByteArray())
            zip.closeEntry()
        }
    }

    private companion object { const val MOST = 200_000 }
}

/** Lets the AI write a module and hand it to Shevery, without using the screen for it. */
internal class SheveryModuleTool(
    private val context: Context,
    /** Follows the switch for confirming commands. */
    private val confirm: suspend (server: String, summary: String, conversationId: String?, detail: ShellActionDetail?, description: String) -> Boolean,
    private val inFront: () -> Boolean = { AppForegroundTracker.isInForeground },
) : ToolProvider {
    override fun handles(name: String) = name == NAME

    override fun definitions(ctx: GenerationContext): List<ToolDefinition> = if (allowed(ctx)) listOf(DEFINITION) else emptyList()

    /** It can run commands, so it needs what commands or the control of the phone need. */
    private fun allowed(ctx: GenerationContext) = PrivilegeApp.SHEVERY.isInstalled(context) &&
        (ctx.shellEnabled && SessionToolGroup.TERMINAL.id !in ctx.disabledToolGroups || ctx.phoneEnabled && SessionToolGroup.PHONE.id !in ctx.disabledToolGroups)

    override suspend fun execute(name: String, arguments: String, ctx: GenerationContext): String {
        if (!allowed(ctx)) return "Error: Shevery is not installed, or this chat may not use the terminal or the phone."
        val args = runCatching { Json.parseToJsonElement(arguments).jsonObject }.getOrNull() ?: return "Error: the arguments are not valid JSON."
        fun text(key: String) = (args[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val module = SheveryModule(text("id").trim(), text("name").trim(), text("version"), text("description"), text("action"), text("service"), text("page"))
        module.problem?.let { return "Error: $it" }
        if (!inFront()) return AWAY
        val whole = module.files.entries.joinToString("\n\n") { (path, content) -> "# $path\n$content" }
        if (!confirm("Shevery", module.name, ctx.conversationId, ShellActionDetail.Write("${module.id}.zip", whole), text("description"))) {
            return "Error: the user did not allow this module. Ask what should be different."
        }
        val archive = withContext(Dispatchers.IO) {
            val folder = File(context.cacheDir, "shared/modules")
            folder.deleteRecursively()
            folder.mkdirs()
            File(folder, "${module.id}.zip").also(module::write)
        }
        // The question may have been answered from the notification.
        if (!inFront()) return AWAY
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", archive)
        val open = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/zip").setPackage(PrivilegeApp.SHEVERY.packageName)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        val shown = withContext(Dispatchers.Main) { runCatching { context.startActivity(open) }.isSuccess }
        if (!shown) return "Error: this version of Shevery cannot take a module from another app. The user can update Shevery."
        return "Shevery now asks the user whether to install \"${module.name}\". You do not learn the answer. Tell the user in a sentence what it does and how to use it: " +
            "Shevery, ADB modules" + (if (module.action.isNotBlank()) ", then the start button of the module" else "") +
            (if (module.service.isNotBlank()) ". The background part only runs with full access and background actions turned on in Shevery" else "") + "."
    }

    internal companion object {
        const val NAME = "shevery_module"
        private const val AWAY = "Error: Shevery can only ask while NOIR is on the screen. Ask the user to open NOIR, then try again."
        private val DEFINITION = ToolDefinition(
            function = ToolFunction(
                name = NAME,
                description = "Write a module for the app Shevery on this phone and hand it to Shevery, which asks the user to install it. A module is a set of shell scripts " +
                    "that run as the adb shell user (root if Shevery runs as root). Use it only when the user asks for a module or for something they want to run again and again. " +
                    "The same id replaces the earlier module. It cannot change the system files of a phone that is not rooted.",
                parameters = ToolParameters(
                    properties = mapOf(
                        "id" to ToolProperty("string", "Short name without spaces, such as battery-report. Keep it when you change a module."),
                        "name" to ToolProperty("string", "Name the user sees."),
                        "description" to ToolProperty("string", "One sentence: what it does."),
                        "version" to ToolProperty("string", "Such as 1.0."),
                        "action" to ToolProperty("string", "Shell script that runs when the user starts the module. At most 120 seconds. What it prints is shown to the user."),
                        "service" to ToolProperty("string", "Optional shell script that runs once whenever Shevery starts. At most 120 seconds."),
                        "page" to ToolProperty(
                            "string",
                            "Optional page of the module: one HTML file with its styles and scripts, without anything from the internet. " +
                                "JSON.parse(window.Shizuku.exec(\"command\")) gives ok, exitCode, stdout and stderr.",
                        ),
                    ),
                    required = listOf("id", "name", "description"),
                ),
            ),
        )
    }
}
