package com.newoether.agora.assistant

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt
import org.json.JSONObject

/** Runs the `device_` tools with the intents Android offers for them. Answers are for the model. */
internal class DeviceActions(
    private val context: Context,
    /** Called after another app was opened, so that the panel gets out of its way. */
    private val opened: () -> Unit = AssistantPanelSession::makeRoom,
) {
    private val contacts = DeviceContacts(context)
    private val calendar = DeviceCalendar(context)

    fun run(name: String, input: JSONObject): String = when (name.removePrefix(DeviceToolProvider.PREFIX)) {
        "status" -> status()
        "alarm" -> alarm(input)
        "timer" -> timer(input)
        "open_app" -> openApp(input.getString("name"))
        "open_link" -> openLink(input.getString("target").trim())
        "find_contact" -> contacts.find(input.getString("name"))
        "dismiss_alarm" -> dismissAlarm(input.optString("which"))
        "navigate" -> navigate(input)
        "play" -> play(input)
        "control" -> control(
            input.getString("what").lowercase(Locale.ROOT).trim(),
            input.getString("value").lowercase(Locale.ROOT).trim(),
        )
        "calendar_event" -> calendar.add(input) { start(it) }
        "agenda" -> calendar.read(input)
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

    private fun matches(wanted: String): List<Triple<ActivityInfo, String, Int>> {
        val packages = context.packageManager
        return packages.queryIntentActivities(launcher(), 0).map {
            val label = it.loadLabel(packages).toString()
            Triple(it.activityInfo, label, appMatch(wanted, label, it.activityInfo.packageName))
        }.filter { it.third > 0 }.sortedByDescending { it.third }
    }

    private fun launcher() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

    private fun appNamed(wanted: String): String? = matches(wanted).firstOrNull()?.first?.packageName

    private fun openApp(wanted: String): String {
        val matches = matches(wanted)
        val (info, label, score) = matches.firstOrNull() ?: return "Error: no app called \"$wanted\" is installed."
        start(launcher().setClassName(info.packageName, info.name).addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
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

    private fun navigate(input: JSONObject): String {
        val place = input.getString("destination")
        val mode = input.optString("mode").lowercase(Locale.ROOT)
            .takeIf { it in setOf("driving", "walking", "bicycling", "transit") } ?: "driving"
        val show = input.optString("show").lowercase(Locale.ROOT)
        val app = input.optString("app").ifBlank { null }?.let { appNamed(it) ?: return "Error: no app called \"$it\" is installed." }
        val point = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(place)))
        if (show == "place") {
            start(point.setPackage(app))
            return "The place is shown on the map."
        }
        // Google Maps starts guiding at once with this address. It has none for buses and trains.
        val guide = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${Uri.encode(place)}&mode=${MODES[mode]}"))
        if (show != "directions" && mode != "transit") {
            if (app == WAZE) {
                start(Intent(Intent.ACTION_VIEW, Uri.parse("https://waze.com/ul?navigate=yes&q=" + Uri.encode(place))).setPackage(WAZE))
                return "Navigation to $place is starting in Waze."
            }
            for (guiding in listOfNotNull(app ?: MAPS)) try {
                start(guide.setPackage(guiding))
                return "Navigation to $place is starting."
            } catch (_: ActivityNotFoundException) {
                // Another maps app shows the place instead.
            }
        }
        val address = "https://www.google.com/maps/dir/?api=1&destination=" + Uri.encode(place) + "&travelmode=$mode"
        return try {
            start(Intent(Intent.ACTION_VIEW, Uri.parse(address)).setPackage(app ?: MAPS))
            "Directions to $place are open. The user starts them there."
        } catch (_: ActivityNotFoundException) {
            start(point.setPackage(app))
            "The place is open in the maps app. The user starts the navigation there."
        }
    }

    private fun play(input: JSONObject): String {
        val app = input.optString("app").ifBlank { null }?.let { appNamed(it) ?: return "Error: no app called \"$it\" is installed." }
        start(
            Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
                .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                .putExtra(SearchManager.QUERY, input.getString("query")).setPackage(app),
        )
        return "The music app was asked to play it."
    }

    private fun dismissAlarm(which: String): String {
        val intent = Intent(AlarmClock.ACTION_DISMISS_ALARM)
        val time = Regex("(\\d{1,2}):(\\d{2})").matchEntire(which.trim())
        when {
            which.isBlank() || which == "next" -> intent.putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_NEXT)
            which == "all" -> intent.putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_ALL)
            time != null -> {
                val hour = time.groupValues[1].toInt()
                intent.putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_TIME)
                    .putExtra(AlarmClock.EXTRA_HOUR, (hour + 11) % 12 + 1).putExtra(AlarmClock.EXTRA_MINUTES, time.groupValues[2].toInt())
                    .putExtra(AlarmClock.EXTRA_IS_PM, hour >= 12)
            }
            else -> intent.putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_LABEL).putExtra(AlarmClock.EXTRA_MESSAGE, which)
        }
        start(intent)
        return "The clock app was asked to turn it off. It may ask the user which one."
    }

    private fun brightness(value: String): String {
        val percent = value.removeSuffix("%").trim().toIntOrNull()?.takeIf { it in 0..100 }
        if (percent == null && value != "auto") return "Error: brightness takes 0 to 100 or auto."
        if (!Settings.System.canWrite(context)) return "Error: NOIR may not change system settings. The user can allow it under Phone Use."
        val resolver = context.contentResolver
        Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, if (percent == null) 1 else 0)
        percent?.let { Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, (it * 255 / 100).coerceAtLeast(1)) }
        return "Brightness is set."
    }

    private fun control(what: String, value: String): String = when (what) {
        "media" -> media(value)
        "volume" -> volume(value)
        "flashlight" -> flashlight(value)
        "brightness" -> brightness(value)
        "settings" -> {
            start(Intent(SETTINGS_PAGES[value] ?: Settings.ACTION_SETTINGS))
            "The settings page is open. Change it there with phone_do turn_on or turn_off, if you have that tool. Otherwise the user does it."
        }
        else -> "Error: what is media, volume, brightness, flashlight or settings."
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

    private fun audio() = context.getSystemService(AudioManager::class.java)

    private fun volumePercent(audio: AudioManager) = audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 /
        audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)

    internal companion object {
        const val EXACT = 4
        private const val MAPS = "com.google.android.apps.maps"
        private const val WAZE = "com.waze"
        private val MODES = mapOf("driving" to "d", "walking" to "w", "bicycling" to "b")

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

        fun plain(text: String) =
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
