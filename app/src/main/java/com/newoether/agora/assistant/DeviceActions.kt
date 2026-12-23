package com.newoether.agora.assistant

import android.Manifest
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import com.newoether.agora.util.withAppLocale
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

/** Runs the `device_` tools with the intents Android offers for them. Answers are for the model. */
internal class DeviceActions(
    private val context: Context,
    /** Called after another app was opened, so that the panel gets out of its way. */
    private val opened: () -> Unit = AssistantPanelSession::makeRoom,
) {
    fun run(name: String, input: JSONObject): String = when (name.removePrefix(DeviceToolProvider.PREFIX)) {
        "status" -> status()
        "alarm" -> alarm(input)
        "timer" -> timer(input)
        "open_app" -> openApp(input.getString("name"))
        "open_link" -> openLink(input.getString("target").trim())
        "find_contact" -> findContact(input.getString("name"))
        "call" -> call(input.getString("number"))
        "message" -> message(input)
        "navigate" -> navigate(input)
        "play" -> play(input.getString("query"))
        "control" -> control(
            input.getString("what").lowercase(Locale.ROOT).trim(),
            input.getString("value").lowercase(Locale.ROOT).trim(),
        )
        "calendar_event" -> calendarEvent(input)
        else -> "Error: unknown action $name"
    }

    private fun start(intent: Intent, opensApp: Boolean = true) {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        if (opensApp) opened()
    }

    private fun status(): String {
        val battery = context.getSystemService(BatteryManager::class.java)
        return JSONObject()
            .put("local_time", SimpleDateFormat("EEEE yyyy-MM-dd'T'HH:mm", Locale.US).format(Date()))
            .put("time_zone", TimeZone.getDefault().id)
            .put("battery_percent", battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
            .put("charging", battery.isCharging)
            .put("media_volume_percent", volumePercent(audio()))
            .toString()
    }

    private fun alarm(input: JSONObject): String {
        val hour = input.getInt("hour")
        val minute = input.getInt("minute")
        if (hour !in 0..23 || minute !in 0..59) return "Error: not a time of day."
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        input.optString("label").ifBlank { null }?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        val days = alarmDays(input.optString("days"))
        if (days.isNotEmpty()) intent.putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, ArrayList(days))
        start(intent, opensApp = false)
        return "The clock app was asked to set an alarm for ${"%02d:%02d".format(Locale.ROOT, hour, minute)}."
    }

    private fun timer(input: JSONObject): String {
        val seconds = input.getInt("seconds")
        if (seconds !in 1..86_400) return "Error: a timer is 1 second to 24 hours long."
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        input.optString("label").ifBlank { null }?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        start(intent, opensApp = false)
        return "The clock app was asked to start a timer of $seconds seconds."
    }

    private fun openApp(wanted: String): String {
        val packages = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val matches = packages.queryIntentActivities(launcher, 0)
            .map { Triple(it.activityInfo, it.loadLabel(packages).toString(), 0) }
            .map { (info, label, _) -> Triple(info, label, appMatch(wanted, label, info.packageName)) }
            .filter { it.third > 0 }
        val (info, label, score) = matches.maxByOrNull { it.third }
            ?: return "Error: no app called \"$wanted\" is installed."
        start(
            Intent(launcher).setClassName(info.packageName, info.name)
                .addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
        )
        val others = matches.map { it.second }.distinct()
        return "Opened $label." +
            if (score < EXACT && others.size > 1) " Other apps with a similar name: $others" else ""
    }

    private fun openLink(target: String): String {
        when {
            Regex("(?i)https?://.+").matches(target) -> browse(target)
            Regex("[^\\s:/]+\\.[a-zA-Z]{2,}(/\\S*)?").matches(target) -> browse("https://$target")
            else -> start(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, target))
        }
        return "Opened."
    }

    private fun browse(address: String) =
        start(Intent(Intent.ACTION_VIEW, Uri.parse(address)).addCategory(Intent.CATEGORY_BROWSABLE))

    private fun findContact(name: String): String {
        if (!mayReadContacts()) return NO_CONTACTS
        val found = contacts(name)
        return if (found.isEmpty()) "No contact with that name." else describe(found)
    }

    private fun call(target: String): String {
        val number = when (val result = resolve(target, email = false)) {
            is Resolved.Address -> result.value
            is Resolved.Failed -> return result.message
        }
        start(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))
        return "The dialer is open with $number. The user still has to press call."
    }

    private fun message(input: JSONObject): String {
        val via = input.optString("via", "sms").lowercase(Locale.ROOT)
        val text = input.getString("text")
        val target = input.getString("to")
        val to = when (val result = resolve(target, email = via == "email" || "@" in target)) {
            is Resolved.Address -> result.value
            is Resolved.Failed -> return result.message
        }
        when {
            "@" in to -> start(
                Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + Uri.encode(to)))
                    .putExtra(Intent.EXTRA_EMAIL, arrayOf(to))
                    .putExtra(Intent.EXTRA_SUBJECT, input.optString("subject"))
                    .putExtra(Intent.EXTRA_TEXT, text),
            )
            via == "email" -> return "Error: that is not an email address."
            via == "whatsapp" -> {
                if (!to.startsWith("+")) return "Error: WhatsApp needs the number with + and the country code."
                val digits = to.filter { it in '0'..'9' }
                start(Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$digits?text=${Uri.encode(text)}")))
            }
            else -> start(
                Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", to, null)).putExtra("sms_body", text),
            )
        }
        return "The message to $to is filled in. It is not sent yet; the user has to press send."
    }

    private fun navigate(input: JSONObject): String {
        val mode = input.optString("mode").lowercase(Locale.ROOT)
            .takeIf { it in setOf("driving", "walking", "bicycling", "transit") } ?: "driving"
        val address = "https://www.google.com/maps/dir/?api=1&destination=" +
            Uri.encode(input.getString("destination")) + "&travelmode=$mode"
        start(Intent(Intent.ACTION_VIEW, Uri.parse(address)))
        return "Directions are open."
    }

    private fun play(query: String): String {
        start(
            Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
                .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                .putExtra(SearchManager.QUERY, query),
        )
        return "The music app was asked to play it."
    }

    private fun control(what: String, value: String): String = when (what) {
        "media" -> media(value)
        "volume" -> volume(value)
        "flashlight" -> flashlight(value)
        "settings" -> {
            start(Intent(SETTINGS_PAGES[value] ?: Settings.ACTION_SETTINGS))
            "The settings page is open. The user changes it there."
        }
        else -> "Error: what is media, volume, flashlight or settings."
    }

    private fun media(value: String): String {
        val key = MEDIA_KEYS[value] ?: return "Error: media takes play, pause, next, previous or stop."
        val now = SystemClock.uptimeMillis()
        val audio = audio()
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, key, 0))
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, key, 0))
        return "Done."
    }

    private fun volume(value: String): String {
        val audio = audio()
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val current = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val step = (max / 8).coerceAtLeast(1)
        val next = when (value) {
            "up" -> current + step
            "down" -> current - step
            else -> value.removeSuffix("%").trim().toFloatOrNull()?.takeIf(Float::isFinite)
                ?.let { (it * max / 100f).roundToInt() }
                ?: return "Error: volume takes 0 to 100, up or down."
        }
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, next.coerceIn(0, max), AudioManager.FLAG_SHOW_UI)
        return "Media volume is now ${volumePercent(audio)} percent."
    }

    private fun flashlight(value: String): String {
        if (value != "on" && value != "off") return "Error: flashlight takes on or off."
        val cameras = context.getSystemService(CameraManager::class.java)
        val camera = cameras.cameraIdList.firstOrNull {
            cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return "Error: this device has no flashlight."
        cameras.setTorchMode(camera, value == "on")
        return "The flashlight is $value."
    }

    private fun calendarEvent(input: JSONObject): String {
        val form = SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US).apply { isLenient = false }
        val begin: Long
        val end: Long
        try {
            begin = checkNotNull(form.parse(input.getString("start"))).time
            end = input.optString("end").ifBlank { null }?.let { checkNotNull(form.parse(it)).time }
                ?: (begin + 3_600_000L)
        } catch (_: ParseException) {
            return "Error: times look like 2026-01-31T14:30."
        }
        if (end < begin) return "Error: the event ends before it starts."
        start(
            Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
                .putExtra(CalendarContract.Events.TITLE, input.getString("title"))
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
                .putExtra(CalendarContract.Events.EVENT_LOCATION, input.optString("location"))
                .putExtra(CalendarContract.Events.DESCRIPTION, input.optString("notes")),
        )
        return "The event is filled in. It is not saved yet; the user has to save it."
    }

    private data class Contact(val name: String, val address: String, val type: String?)

    private sealed interface Resolved {
        data class Address(val value: String) : Resolved
        data class Failed(val message: String) : Resolved
    }

    private fun mayReadContacts() =
        context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /** Numbers first, then email addresses ([Contact.type] is null for those). */
    private fun contacts(name: String): List<Contact> = buildList {
        for (source in listOf(Phone.CONTENT_FILTER_URI, Email.CONTENT_FILTER_URI)) {
            val email = source == Email.CONTENT_FILTER_URI
            context.contentResolver.query(
                Uri.withAppendedPath(source, Uri.encode(name)),
                arrayOf(Phone.DISPLAY_NAME, Phone.DATA1, Phone.DATA2), null, null, null,
            )?.use { rows ->
                while (rows.moveToNext() && size < MAX_CONTACTS) {
                    val address = rows.getString(1) ?: continue
                    val type = if (email) null else Phone.getTypeLabel(
                        context.withAppLocale("en").resources, rows.getInt(2), "other",
                    ).toString()
                    add(Contact(rows.getString(0).orEmpty(), address, type))
                }
            }
        }
    }

    private fun describe(found: List<Contact>) = JSONArray(
        found.map {
            JSONObject().put("name", it.name).put(if (it.type == null) "email" else "number", it.address)
                .putOpt("type", it.type)
        },
    ).toString()

    private fun resolve(target: String, email: Boolean): Resolved {
        val wanted = target.trim()
        if (Regex("[+0-9 ()./*#-]{2,}").matches(wanted) || "@" in wanted) return Resolved.Address(wanted)
        if (!mayReadContacts()) return Resolved.Failed(NO_CONTACTS)
        val found = contacts(wanted)
        val exact = found.filter { (it.type == null) == email && plain(it.name) == plain(wanted) }
            .map { it.address }.distinct()
        return when {
            exact.size == 1 -> Resolved.Address(exact.single())
            found.isEmpty() -> Resolved.Failed("Error: no contact called \"$wanted\".")
            else -> Resolved.Failed(
                "Error: not clear which one is meant. Ask the user. Found: ${describe(found)}",
            )
        }
    }

    private fun audio() = context.getSystemService(AudioManager::class.java)

    private fun volumePercent(audio: AudioManager) = audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 /
        audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)

    internal companion object {
        const val EXACT = 4
        private const val MAX_CONTACTS = 12
        private const val NO_CONTACTS = "Error: this app may not read contacts. The user can allow it in the " +
            "assistant's setup. A phone number works without that."

        private val MEDIA_KEYS = mapOf(
            "play" to KeyEvent.KEYCODE_MEDIA_PLAY,
            "pause" to KeyEvent.KEYCODE_MEDIA_PAUSE,
            "next" to KeyEvent.KEYCODE_MEDIA_NEXT,
            "previous" to KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            "stop" to KeyEvent.KEYCODE_MEDIA_STOP,
        )

        private val SETTINGS_PAGES = mapOf(
            "wifi" to Settings.ACTION_WIFI_SETTINGS,
            "bluetooth" to Settings.ACTION_BLUETOOTH_SETTINGS,
            "display" to Settings.ACTION_DISPLAY_SETTINGS,
            "sound" to Settings.ACTION_SOUND_SETTINGS,
            "battery" to Intent.ACTION_POWER_USAGE_SUMMARY,
            "location" to Settings.ACTION_LOCATION_SOURCE_SETTINGS,
            "apps" to Settings.ACTION_APPLICATION_SETTINGS,
            "notifications" to "android.settings.NOTIFICATION_SETTINGS",
        )

        private fun plain(text: String) =
            text.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), "")

        /** How well [label] fits the name the user said: 0 not at all, [EXACT] the very same. */
        fun appMatch(wanted: String, label: String, packageName: String): Int {
            val name = plain(label)
            val asked = plain(wanted)
            return when {
                name.isEmpty() || asked.isEmpty() -> 0
                name == asked || packageName == wanted -> EXACT
                name.startsWith(asked) -> 3
                asked.length > 2 && asked in name -> 2
                name.length > 3 && name in asked -> 1
                else -> 0
            }
        }

        /** [java.util.Calendar] day numbers in "mon, tue and Friday". */
        fun alarmDays(text: String): List<Int> = text.lowercase(Locale.ROOT).split(Regex("[^a-z]+"))
            .filter { it.length >= 3 }
            .mapNotNull { word ->
                listOf("sun", "mon", "tue", "wed", "thu", "fri", "sat").indexOf(word.take(3))
                    .takeIf { it >= 0 }?.plus(1)
            }.distinct()
    }
}
