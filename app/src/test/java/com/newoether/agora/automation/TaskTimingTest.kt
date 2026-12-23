package com.newoether.agora.automation

import com.newoether.agora.data.local.TaskEntity
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskTimingTest {
    private val tokyo = ZoneId.of("Asia/Tokyo")
    private fun at(hour: Int, minute: Int, day: Int = 5) =
        LocalDateTime.of(2026, 3, day, hour, minute).atZone(tokyo).toInstant().toEpochMilli()

    private fun task(place: String, cron: String = "0 9 * * *", runAt: Long? = null) = TaskEntity(
        id = "t", name = "n", prompt = "p", cronExpr = cron, nextRunAt = 0L, runAt = runAt, runsOn = place,
        serverJson = TaskLink("a", "Asia/Tokyo", ServerTask(waitMinutes = 20)).encode(),
    )

    @Test fun thePhoneWaitsForTheServerAndNamesTheSameMinute() {
        val task = task(TaskPlace.SERVER_PHONE)
        assertEquals(at(9, 20), task.nextFireAfter(at(8, 0)))
        // Between the planned time and the phone's turn, today's run is still ahead.
        assertEquals(at(9, 20), task.nextFireAfter(at(9, 5)))
        assertEquals(at(9, 20, day = 6), task.nextFireAfter(at(9, 20)))
        assertEquals(at(9, 0) / 1000, task.dueSecond(at(9, 20)))
        assertEquals(at(9, 0), task(TaskPlace.SERVER).nextFireAfter(at(8, 0)))
    }

    @Test fun aSingleRunWaitsTooAndEndsAfterwards() {
        val task = task(TaskPlace.SERVER_PHONE, cron = "", runAt = at(9, 0))
        assertEquals(at(9, 20), task.nextFireAfter(at(9, 10)))
        assertNull(task.nextFireAfter(at(9, 20)))
    }

    @Test fun phoneTasksUseThePhonesClockAndUnreadableLinksAreIgnored() {
        assertEquals(java.util.TimeZone.getDefault(), task(TaskPlace.PHONE).zone)
        val broken = task(TaskPlace.SERVER_PHONE).copy(serverJson = "{")
        assertEquals(TaskLink(), broken.link)
        assertEquals(15 * 60_000L, broken.phoneDelayMs)
    }

    @Test fun onlyAddressesOfTheHomeNetworkAreLocal() {
        listOf("http://192.168.1.5:8080/v1", "http://10.0.0.2", "http://172.20.0.1", "http://100.100.1.1", "http://localhost:1",
            "http://box:11434", "http://box.local", "http://[::1]:80", "http://[fd00::1]").forEach { assertTrue(it, isLocalAddress(it)) }
        listOf("https://api.example.com/v1", "http://172.32.0.1", "http://8.8.8.8", "http://100.1.1.1", "https://fd.example.com",
            "https://10.0.0.2.example.com", "", null).forEach { assertFalse("$it", isLocalAddress(it)) }
    }
}
