package com.newoether.agora.sync.noir

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.automation.ServerTask
import com.newoether.agora.automation.TaskPlace
import com.newoether.agora.automation.TaskReport
import com.newoether.agora.automation.TaskServerException
import com.newoether.agora.automation.TaskTurn
import com.newoether.agora.automation.link
import com.newoether.agora.data.local.ChatDatabase
import com.newoether.agora.data.local.TaskEntity
import com.newoether.agora.data.repository.TaskRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NoirTasksTest {
    private val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(),
        ChatDatabase::class.java).allowMainThreadQueries().build()
    private val tasks = TaskRepository(database.chatDao())
    private val scope = CoroutineScope(Dispatchers.Default)
    private val api = mockk<NoirSyncApi>()
    private val account = MutableStateFlow<NoirAccount?>(NoirAccount(api, "account", "owner", true))
    private val connection = mockk<NoirConnection>(relaxed = true) {
        every { account } returns this@NoirTasksTest.account
        every { checkSession(any(), any()) } answers { (secondArg<Exception>() as? NoirHttpException)?.status == 401 }
    }
    private val kept = object : NoirReportStore { override var saved = emptySet<String>() }

    private val there = linkedMapOf<String, ServerTask>()
    private val calls = mutableListOf<Pair<String, JsonObject>>()
    private var failure: IOException? = null
    private var clock = 1.0

    private val noir = NoirTasks(connection, tasks, scope, "Phone (1a2b)", kept,
        storeShared = { tasks.upsertTask(it) }, dropShared = { tasks.deleteTask(it) })

    init {
        coEvery { api.tasks() } coAnswers { failure?.let { throw it }; NoirTaskList(there.values.toList(), "UTC") }
        coEvery { api.task(any(), any()) } coAnswers {
            failure?.let { throw it }
            val body = secondArg<JsonObject>()
            fun text(name: String) = body[name]?.jsonPrimitive?.takeIf { it.isString }?.content
            calls += firstArg<String>() to body
            when (firstArg<String>()) {
                "" -> text("new_id")!!.let { id ->
                    there[id] = ServerTask(id = id, name = text("name")!!, prompt = text("prompt")!!, cron = text("cron")!!,
                        enabled = body.getValue("enabled").jsonPrimitive.int, runAt = body.getValue("run_at").jsonPrimitive.doubleOrNull,
                        runsOn = text("runs_on")!!, device = text("device"), updatedAt = ++clock)
                    NoirTaskReply(id, clock)
                }
                "delete" -> NoirTaskReply().also { there.remove(text("id")) }
                "claim" -> NoirTaskReply(yours = false, by = "server", state = "done")
                else -> NoirTaskReply()
            }
        }
    }

    @After fun tearDown() {
        scope.cancel()
        database.close()
    }

    private fun task(id: String, place: String = TaskPlace.PHONE) =
        TaskEntity(id = id, name = "Name $id", prompt = "p", cronExpr = "0 9 * * *", nextRunAt = 0L, runsOn = place)
    private fun local(id: String) = runBlocking { tasks.getTask(id) }

    @Test fun bothSidesShowTheSameTasks() = runBlocking {
        tasks.upsertTask(task("mine").copy(prompt = "x".repeat(5000)))
        tasks.upsertTask(task("gone", TaskPlace.SERVER))
        there["web"] = ServerTask(id = "web", name = "Web", prompt = "p", cron = "0 8 * * *", updatedAt = 1.0)
        there["other"] = ServerTask(id = "other", name = "Other", prompt = "p", cron = "0 8 * * *", runsOn = "phone", device = "Tablet")
        there["deleted"] = ServerTask(id = "deleted", name = "D", prompt = "p", cron = "0 8 * * *", runsOn = "phone", device = "Phone (1a2b)")
        noir.sync()

        assertEquals(TaskPlace.SERVER, local("web")?.runsOn)
        assertEquals("UTC", local("web")?.link?.zone)
        assertEquals(TaskPlace.OTHER_PHONE, local("other")?.runsOn)
        assertNull(local("gone"))
        assertFalse("deleted" in there)
        assertEquals("Phone (1a2b)", there.getValue("mine").device)
        assertEquals(4000, there.getValue("mine").prompt.length)
        assertEquals(TaskPlace.PHONE, local("mine")?.runsOn)
        assertEquals(5000, local("mine")?.prompt?.length)
        assertTrue(noir.connected)

        // Nothing changed, so nothing is written again.
        calls.clear()
        noir.sync()
        assertTrue(calls.isEmpty())

        // The website removes a listing: the task of this phone stays, and is listed again.
        there.remove("mine")
        noir.sync()
        assertTrue("mine" in there)
    }

    @Test fun whatChangesDuringARoundIsSentRightAfterIt() = runBlocking {
        val asked = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Unit>()
        var lists = 0
        coEvery { api.tasks() } coAnswers {
            val list = NoirTaskList(there.values.toList(), "UTC")
            if (++lists == 1) { asked.complete(Unit); answer.await() }
            list
        }
        // Unconfined: the wish is noted before refresh() returns.
        val here = NoirTasks(connection, tasks, CoroutineScope(scope.coroutineContext + Dispatchers.Unconfined), "Phone (1a2b)", kept,
            storeShared = { tasks.upsertTask(it) }, dropShared = { tasks.deleteTask(it) })
        val round = scope.async { here.sync() }
        asked.await()
        here.refresh()
        answer.complete(Unit)
        withTimeout(10_000) { round.await() }
        assertEquals(2, lists)
        here.sync()
        assertEquals("only one more round", 3, lists)
    }

    @Test fun withoutTheServerNothingIsLost() = runBlocking {
        tasks.upsertTask(task("shared", TaskPlace.SERVER_PHONE))
        failure = IOException("offline")
        noir.sync()
        assertEquals(TaskPlace.SERVER_PHONE, local("shared")?.runsOn)
        assertTrue(runCatching { noir.save(task("shared", TaskPlace.SERVER), false) }.exceptionOrNull() is TaskServerException)
        // An older server has no list to share.
        failure = NoirHttpException(404, "")
        noir.sync()
        assertFalse(noir.connected)
        assertEquals(TaskPlace.SERVER_PHONE, local("shared")?.runsOn)
    }

    @Test fun aRunIsClaimedAndItsReportWaitsForAConnection() = runBlocking {
        val shared = task("s", TaskPlace.SERVER_PHONE)
        val linked = shared.copy(serverJson = noir.save(shared, false).encode())
        assertEquals(TaskTurn.TAKEN, noir.claim(linked, 60))
        failure = IOException("offline")
        assertEquals(TaskTurn.UNREACHABLE, noir.claim(linked, 60))
        noir.finish(linked, 60, TaskReport(true, "a", false, "ok"))
        assertEquals(1, kept.saved.size)
        failure = null
        noir.sync()
        assertTrue(kept.saved.isEmpty())
        assertEquals(JsonPrimitive(60L), calls.last { it.first == "finish" }.second["due"])
        failure = NoirHttpException(401, "")
        assertEquals(TaskTurn.SIGNED_OUT, noir.claim(linked, 60))
        account.value = null
        assertEquals(TaskTurn.SIGNED_OUT, noir.claim(linked, 60))
    }
}
