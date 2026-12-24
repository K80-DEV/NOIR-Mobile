package com.newoether.agora.assistant

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import android.provider.CalendarContract.Reminders
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject

/** The phone's calendars: what is coming up, and new entries. */
internal class DeviceCalendar(private val context: Context) {
    private fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    fun add(input: JSONObject, start: (Intent) -> Unit): String {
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
        val title = input.getString("title")
        if (granted(Manifest.permission.WRITE_CALENDAR) && granted(Manifest.permission.READ_CALENDAR)) {
            calendar()?.let { (id, name) ->
                val values = ContentValues().apply {
                    put(Events.CALENDAR_ID, id)
                    put(Events.TITLE, title)
                    put(Events.DTSTART, begin)
                    put(Events.DTEND, end)
                    put(Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
                    put(Events.EVENT_LOCATION, input.optString("location"))
                    put(Events.DESCRIPTION, input.optString("notes"))
                }
                val saved = context.contentResolver.insert(Events.CONTENT_URI, values)?.let(ContentUris::parseId)
                if (saved != null) {
                    context.contentResolver.insert(Reminders.CONTENT_URI, ContentValues().apply {
                        put(Reminders.EVENT_ID, saved)
                        put(Reminders.MINUTES, REMIND_MINUTES)
                        put(Reminders.METHOD, Reminders.METHOD_ALERT)
                    })
                    return "\"$title\" is saved in the calendar $name, with a reminder $REMIND_MINUTES minutes before."
                }
            }
        }
        start(
            Intent(Intent.ACTION_INSERT, Events.CONTENT_URI)
                .putExtra(Events.TITLE, title)
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
                .putExtra(Events.EVENT_LOCATION, input.optString("location"))
                .putExtra(Events.DESCRIPTION, input.optString("notes")),
        )
        return "The event is filled in. It is not saved yet; the user has to save it."
    }

    /** The main calendar the user can write to. */
    private fun calendar(): Pair<Long, String>? = context.contentResolver.query(
        Calendars.CONTENT_URI, arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.IS_PRIMARY),
        "${Calendars.VISIBLE}=1 AND ${Calendars.CALENDAR_ACCESS_LEVEL}>=${Calendars.CAL_ACCESS_CONTRIBUTOR}", null, null,
    )?.use { rows ->
        val found = ArrayList<Triple<Long, String, Int>>()
        while (rows.moveToNext()) found += Triple(rows.getLong(0), rows.getString(1).orEmpty(), rows.getInt(2))
        found.maxByOrNull { it.third }?.let { it.first to it.second }
    }

    fun read(input: JSONObject): String {
        if (!granted(Manifest.permission.READ_CALENDAR)) {
            return "Error: this app may not read the calendar. The user can allow it in the assistant's setup."
        }
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }
        val from = try {
            input.optString("from").ifBlank { null }?.let { checkNotNull(day.parse(it.take(10))) } ?: checkNotNull(day.parse(day.format(Date())))
        } catch (_: ParseException) {
            return "Error: from looks like 2026-01-31."
        }
        val to = Calendar.getInstance().apply { time = from; add(Calendar.DATE, input.optInt("days", 1).coerceIn(1, 60)) }.timeInMillis
        val uri = Instances.CONTENT_URI.buildUpon().let { ContentUris.appendId(it, from.time); ContentUris.appendId(it, to) }.build()
        val clock = SimpleDateFormat("EEE yyyy-MM-dd'T'HH:mm", Locale.US)
        // Whole days are stored in UTC, whatever the phone's time zone is.
        val whole = SimpleDateFormat("EEE yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val events = JSONArray()
        context.contentResolver.query(
            uri, arrayOf(Instances.TITLE, Instances.BEGIN, Instances.END, Instances.ALL_DAY, Instances.EVENT_LOCATION),
            "${Instances.VISIBLE}=1", null, "${Instances.BEGIN} ASC",
        )?.use { rows ->
            while (rows.moveToNext() && events.length() < MOST_EVENTS) {
                val event = JSONObject().put("title", rows.getString(0).orEmpty().take(200))
                if (rows.getInt(3) == 1) event.put("day", whole.format(Date(rows.getLong(1))))
                else event.put("start", clock.format(Date(rows.getLong(1)))).put("end", clock.format(Date(rows.getLong(2))))
                rows.getString(4)?.takeIf { it.isNotBlank() }?.let { event.put("location", it.take(200)) }
                events.put(event)
            }
        }
        return if (events.length() == 0) "Nothing in the calendar for that time." else events.toString()
    }

    private companion object {
        const val REMIND_MINUTES = 30
        const val MOST_EVENTS = 60
    }
}
