package com.newoether.agora.planner

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract.Instances
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/** The phone's calendars, only to look at. */
internal object PhoneEvents {
    fun allowed(context: Context) = context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun between(context: Context, from: LocalDateTime, to: LocalDateTime, zone: ZoneId = ZoneId.systemDefault()): List<PlanEvent> {
        if (!allowed(context)) return emptyList()
        fun millis(at: LocalDateTime) = at.atZone(zone).toInstant().toEpochMilli()
        val uri = Instances.CONTENT_URI.buildUpon().let { ContentUris.appendId(it, millis(from)); ContentUris.appendId(it, millis(to) - 1) }.build()
        return runCatching {
            context.contentResolver.query(uri, arrayOf(Instances.TITLE, Instances.BEGIN, Instances.END, Instances.ALL_DAY, Instances.EVENT_LOCATION), "${Instances.VISIBLE}=1", null, "${Instances.BEGIN} ASC")?.use { rows ->
                buildList {
                    while (rows.moveToNext() && size < 1000) {
                        val whole = rows.getInt(3) == 1
                        fun at(column: Int) = LocalDateTime.ofInstant(Instant.ofEpochMilli(rows.getLong(column)), if (whole) ZoneOffset.UTC else zone)
                        // Android keeps the day after the last one.
                        val start = at(1).let { if (whole) it.toLocalDate().toString() else it.format(FORM) }
                        val end = at(2).let { if (whole) it.toLocalDate().minusDays(1).toString() else it.format(FORM) }
                        add(PlanEvent(0, rows.getString(0).orEmpty().ifBlank { "\u2013" }, start, end.takeIf { it > start }.orEmpty(), rows.getString(4).orEmpty()))
                    }
                }
            }
        }.getOrNull().orEmpty().filter(PlanEvent::valid)
    }
}
