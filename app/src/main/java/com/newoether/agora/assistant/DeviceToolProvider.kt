package com.newoether.agora.assistant

import android.content.ActivityNotFoundException
import android.content.Context
import com.newoether.agora.ActivityLanguage
import com.newoether.agora.R
import com.newoether.agora.api.ToolDefinition
import com.newoether.agora.api.ToolFunction
import com.newoether.agora.api.ToolParameters
import com.newoether.agora.api.ToolProperty
import com.newoether.agora.tool.ToolExecutionResult
import com.newoether.agora.tool.ToolPresentationMetadata
import com.newoether.agora.tool.ToolProvider
import com.newoether.agora.util.DebugLog
import com.newoether.agora.util.appLanguageResources
import com.newoether.agora.viewmodel.GenerationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

/**
 * What an assistant can ask the phone to do. Calls, messages and events are only filled in; the
 * user presses call, send or save. The tools are offered while NOIR is the phone's assistant, in
 * normal chats too, but not to scheduled tasks: nobody may be looking then.
 */
internal class DeviceToolProvider(
    private val context: Context,
    private val actions: DeviceActions,
    private val isAssistant: () -> Boolean = { NoirAssistantService.isChosen(context) },
    private val enabled: () -> Boolean,
) : ToolProvider {
    override fun handles(name: String): Boolean = name.startsWith(PREFIX)

    override fun definitions(ctx: GenerationContext): List<ToolDefinition> =
        if (allowed(ctx)) DEFINITIONS else emptyList()

    override fun presentationMetadata(name: String, arguments: String?): ToolPresentationMetadata? =
        if (!handles(name)) null else ToolPresentationMetadata(
            context.appLanguageResources(ActivityLanguage.readPersisted(context)).getString(R.string.assistant_tool),
        )

    override suspend fun execute(name: String, arguments: String, ctx: GenerationContext): String =
        executeOneShotResult(name, arguments, ctx).text

    override suspend fun executeOneShotResult(
        name: String,
        arguments: String,
        ctx: GenerationContext,
    ): ToolExecutionResult {
        val text = if (!allowed(ctx)) "Error: phone actions are turned off." else run(name, arguments)
        return ToolExecutionResult(text = text, isError = text.startsWith("Error"))
    }

    private fun allowed(ctx: GenerationContext) = !ctx.automationCaller && enabled() && isAssistant()

    private suspend fun run(name: String, arguments: String): String = try {
        val input = JSONObject(arguments.ifBlank { "{}" })
        withContext(Dispatchers.Default) { actions.run(name, input) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: ActivityNotFoundException) {
        "Error: no app on this phone can do that."
    } catch (invalid: JSONException) {
        "Error: ${invalid.message}"
    } catch (failure: Exception) {
        DebugLog.w("DeviceTools", name, failure)
        "Error: ${failure.message ?: failure.javaClass.simpleName}"
    }

    internal companion object {
        const val PREFIX = "device_"

        private fun tool(
            name: String,
            description: String,
            required: List<String> = emptyList(),
            vararg fields: Triple<String, String, String>,
        ) = ToolDefinition(
            function = ToolFunction(
                name = PREFIX + name,
                description = description,
                parameters = ToolParameters(
                    properties = fields.associate { (key, type, text) -> key to ToolProperty(type, text) },
                    required = required,
                ),
            ),
        )

        val DEFINITIONS = listOf(
            tool(
                "status",
                "The phone's local date, time, time zone, battery and volume. Use it before setting an " +
                    "alarm or event for a relative time.",
            ),
            tool(
                "alarm", "Set an alarm in the phone's clock app.", listOf("hour", "minute"),
                Triple("hour", "integer", "0 to 23"),
                Triple("minute", "integer", "0 to 59"),
                Triple("label", "string", "Optional name"),
                Triple("days", "string", "Optional repeat, such as mon,tue,fri"),
            ),
            tool(
                "timer", "Start a countdown timer in the phone's clock app.", listOf("seconds"),
                Triple("seconds", "integer", "Length in seconds"),
                Triple("label", "string", "Optional name"),
            ),
            tool(
                "open_app", "Open an installed app by its name.", listOf("name"),
                Triple("name", "string", "App name as shown on the phone"),
            ),
            tool(
                "open_link", "Open a web address, or search the web in the browser.", listOf("target"),
                Triple("target", "string", "https address, or words to search for"),
            ),
            tool(
                "find_contact", "Look up phone numbers and email addresses in the phone's contacts.",
                listOf("name"),
                Triple("name", "string", "Name or part of it"),
            ),
            tool(
                "call", "Open the dialer with a number filled in. The user presses call.", listOf("number"),
                Triple("number", "string", "Phone number, or an exact contact name"),
            ),
            tool(
                "message", "Prepare a message. The user presses send.", listOf("to", "text"),
                Triple("to", "string", "Phone number, email address, or an exact contact name"),
                Triple("text", "string", "The message"),
                Triple("via", "string", "sms (default), whatsapp or email"),
                Triple("subject", "string", "For email"),
            ),
            tool(
                "navigate", "Show directions in the maps app.", listOf("destination"),
                Triple("destination", "string", "Place or address"),
                Triple("mode", "string", "driving (default), walking, bicycling or transit"),
            ),
            tool(
                "play", "Ask the music app to play something.", listOf("query"),
                Triple("query", "string", "Song, artist, album or genre"),
            ),
            tool(
                "control",
                "Control the phone: media (play, pause, next, previous, stop), volume (0 to 100, up or " +
                    "down), flashlight (on or off), or open a settings page.",
                listOf("what", "value"),
                Triple("what", "string", "media, volume, flashlight or settings"),
                Triple(
                    "value", "string",
                    "The value; for settings: wifi, bluetooth, display, sound, battery, location, apps, " +
                        "notifications or main",
                ),
            ),
            tool(
                "calendar_event", "Open a new calendar event filled in. The user saves it.",
                listOf("title", "start"),
                Triple("title", "string", "Title"),
                Triple("start", "string", "Local start, yyyy-MM-dd'T'HH:mm"),
                Triple("end", "string", "Optional local end, same form"),
                Triple("location", "string", "Optional place"),
                Triple("notes", "string", "Optional notes"),
            ),
        )
    }
}
