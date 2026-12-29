package com.newoether.agora.helper

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Reminders
import java.time.ZoneId
import java.time.ZoneOffset

/** The entries that came from messages. Every one keeps its id, so that a later message changes the same one. */
internal interface EventBook {
    val ready: Boolean
    /** An entry with the same name at the same time. */
    fun find(event: Appointment): Long?
    /** The id of the new entry. Null if there is no calendar to write to. */
    fun add(event: Appointment, notes: String): Long?
    /** False if the user removed the entry in the meantime. */
    fun change(id: Long, event: Appointment, notes: String?): Boolean
    fun remove(id: Long): Boolean
}

internal class HelperCalendar(private val context: Context, private val zone: () -> ZoneId = ZoneId::systemDefault) : EventBook {
    private val resolver get() = context.contentResolver
    override val ready get() = listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        .all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun values(event: Appointment, notes: String?) = ContentValues().apply {
        // Android keeps whole days in UTC.
        val used = if (event.wholeDay) ZoneOffset.UTC else zone()
        put(Events.TITLE, event.title)
        put(Events.DTSTART, event.begin().atZone(used).toInstant().toEpochMilli())
        put(Events.DTEND, event.finish().atZone(used).toInstant().toEpochMilli())
        put(Events.ALL_DAY, if (event.wholeDay) 1 else 0)
        put(Events.EVENT_TIMEZONE, if (event.wholeDay) "UTC" else used.id)
        put(Events.EVENT_LOCATION, event.place)
        if (notes != null) put(Events.DESCRIPTION, notes)
    }

    override fun add(event: Appointment, notes: String): Long? {
        if (!ready) return null
        val values = values(event, notes)
        values.put(Events.CALENDAR_ID, calendar() ?: return null)
        val id = resolver.insert(Events.CONTENT_URI, values)?.let(ContentUris::parseId) ?: return null
        resolver.insert(Reminders.CONTENT_URI, ContentValues().apply {
            put(Reminders.EVENT_ID, id)
            put(Reminders.MINUTES, if (event.wholeDay) 12 * 60 else 30)
            put(Reminders.METHOD, Reminders.METHOD_ALERT)
        })
        return id
    }

    override fun find(event: Appointment): Long? = if (!ready) null else resolver.query(
        Events.CONTENT_URI, arrayOf(Events._ID, Events.TITLE), "${Events.DTSTART}=? AND ${Events.DELETED}=0", arrayOf("${values(event, null).getAsLong(Events.DTSTART)}"), null,
    )?.use { rows ->
        while (rows.moveToNext()) if (rows.getString(1).orEmpty().trim().equals(event.title.trim(), true)) return rows.getLong(0)
        null
    }

    private fun calendar(): Long? = resolver.query(
        Calendars.CONTENT_URI, arrayOf(Calendars._ID, Calendars.IS_PRIMARY), "${Calendars.VISIBLE}=1 AND ${Calendars.CALENDAR_ACCESS_LEVEL}>=${Calendars.CAL_ACCESS_CONTRIBUTOR}", null, null,
    )?.use { rows ->
        val found = ArrayList<Pair<Long, Int>>()
        while (rows.moveToNext()) found += rows.getLong(0) to rows.getInt(1)
        found.maxByOrNull { it.second }?.first
    }

    override fun change(id: Long, event: Appointment, notes: String?) =
        ready && resolver.update(ContentUris.withAppendedId(Events.CONTENT_URI, id), values(event, notes), null, null) > 0

    override fun remove(id: Long) = ready && resolver.delete(ContentUris.withAppendedId(Events.CONTENT_URI, id), null, null) > 0
}
