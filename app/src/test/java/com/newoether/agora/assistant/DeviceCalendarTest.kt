package com.newoether.agora.assistant

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract
import androidx.test.core.app.ApplicationProvider
import java.text.SimpleDateFormat
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DeviceCalendarTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val opened = mutableListOf<Intent>()
    private val calendar = DeviceCalendar(app)

    class Store : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, columns: Array<out String>?, where: String?, values: Array<out String>?, order: String?) =
            MatrixCursor(columns).apply {
                if ("calendars" in uri.path.orEmpty()) {
                    addRow(arrayOf<Any>(3L, "Holidays", 0))
                    addRow(arrayOf<Any>(4L, "Mine", 1))
                } else {
                    asked = uri
                    addRow(arrayOf<Any>("Dentist", at("2026-03-01T09:00"), at("2026-03-01T09:30"), 0, "Main St"))
                    addRow(arrayOf<Any>("Birthday", 1_772_323_200_000L, 1_772_409_600_000L, 1, ""))
                }
            }
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            inserted += checkNotNull(values)
            return ContentUris.withAppendedId(uri, 9)
        }
        override fun getType(uri: Uri): String? = null
        override fun delete(uri: Uri, where: String?, values: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, where: String?, arguments: Array<out String>?) = 0
    }

    @Before
    fun setUp() {
        inserted.clear()
        Robolectric.buildContentProvider(Store::class.java).create(ProviderInfo().apply { authority = CalendarContract.AUTHORITY })
    }

    private fun add() = calendar.add(JSONObject(mapOf("title" to "Lunch", "start" to "2026-03-01T12:00"))) { opened += it }

    @Test
    fun eventsAreSavedOnlyWithPermission() {
        assertTrue(add().contains("not saved yet"))
        assertEquals(Intent.ACTION_INSERT, opened.single().action)
        assertTrue(inserted.isEmpty())
        shadowOf(app).grantPermissions(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        assertTrue(add().contains("saved in the calendar Mine"))
        assertEquals(1, opened.size)
        assertEquals(4L, inserted.first().getAsLong(CalendarContract.Events.CALENDAR_ID))
        assertEquals(9L, inserted.last().getAsLong(CalendarContract.Reminders.EVENT_ID))
    }

    @Test
    fun theAgendaCoversTheDaysAskedFor() {
        val ask = JSONObject(mapOf("from" to "2026-03-01", "days" to 2))
        assertTrue(calendar.read(ask).startsWith("Error"))
        shadowOf(app).grantPermissions(Manifest.permission.READ_CALENDAR)
        val events = JSONArray(calendar.read(ask))
        assertEquals("Sun 2026-03-01T09:00", events.getJSONObject(0).getString("start"))
        assertEquals("Sun 2026-03-01", events.getJSONObject(1).getString("day"))
        val (from, to) = checkNotNull(asked).pathSegments.takeLast(2).map { it.toLong() }
        assertEquals(2 * 24 * 3_600_000L, to - from)
        assertTrue(calendar.read(JSONObject(mapOf("from" to "tomorrow"))).startsWith("Error"))
    }

    private companion object {
        val inserted = mutableListOf<ContentValues>()
        var asked: Uri? = null
        fun at(time: String) = checkNotNull(SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US).parse(time)).time
    }
}
