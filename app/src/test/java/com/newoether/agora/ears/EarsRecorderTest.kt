package com.newoether.agora.ears

import android.graphics.Bitmap
import com.newoether.agora.meeting.BIN_MS
import com.newoether.agora.meeting.Meeting
import com.newoether.agora.meeting.MeetingFiles
import com.newoether.agora.meeting.MeetingState
import com.newoether.agora.meeting.Meetings
import com.newoether.agora.meeting.Recording
import com.newoether.agora.meeting.newMeetingId
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import java.io.File
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class EarsRecorderTest {
    @get:Rule
    val folder = TemporaryFolder()

    private class Camera(private val broken: Boolean = false) : Eyes {
        var filming = false
        var paused = false
        var ended: () -> Unit = {}
        override suspend fun look(front: Boolean): Bitmap = error("not here")
        override suspend fun film(target: File, mostBytes: Long, begun: () -> Unit, ended: () -> Unit) {
            if (broken) throw IOException("no camera")
            target.writeText("video")
            filming = true
            this.ended = ended
            begun()
        }
        override fun pause(on: Boolean) { paused = on }
        override suspend fun cut() { filming = false }
    }

    private val files by lazy { spyk(MeetingFiles(File(folder.root, "meetings"))).also { every { it.room() } returns 100L * 1024 * 1024 * 1024 } }
    private val recording = MutableStateFlow<Recording?>(null)
    private val meetings by lazy {
        mockk<Meetings>(relaxed = true) {
            every { this@mockk.files } returns this@EarsRecorderTest.files
            every { this@mockk.recording } returns this@EarsRecorderTest.recording
            every { record(any()) } answers { this@EarsRecorderTest.recording.value = Recording(meeting().id, ms = 400) }
            every { pause() } answers { this@EarsRecorderTest.recording.value = this@EarsRecorderTest.recording.value?.copy(paused = true) }
            every { goOn() } answers { this@EarsRecorderTest.recording.value = this@EarsRecorderTest.recording.value?.copy(paused = false) }
            every { lostMicrophone } answers { lost }
            every { stop(any(), any()) } answers { this@EarsRecorderTest.recording.value = null }
            every { silent() } answers { meeting().id }
        }
    }
    private var ends = 0
    private var lost = false

    private fun meeting(created: Long = 1) = Meeting(newMeetingId(), "Test", created, state = MeetingState.RECORDING).also(files::save)
    private fun TestScope.recorder(camera: Eyes) = EarsRecorder({ meetings }, camera, backgroundScope) { ends++ }

    @Test
    fun `sound and video belong together`() = runTest(UnconfinedTestDispatcher()) {
        val camera = Camera()
        val recorder = recorder(camera)
        recorder.begin(sound = true, video = true)
        assertTrue(recorder.on && recorder.withSound && camera.filming)
        recording.value = recording.value!!.copy(paused = true)
        assertTrue(camera.paused)
        recording.value = recording.value!!.copy(paused = false)
        assertFalse(camera.paused)
        assertTrue(recorder.end(keep = true))
        verify(exactly = 1) { meetings.stop(discard = false, video = 400) }
        assertFalse(recorder.on || camera.filming)
        assertFalse("there is nothing left to end", recorder.end(keep = true))
    }

    @Test
    fun `a recording goes on by itself only if the microphone was taken away`() = runTest(UnconfinedTestDispatcher()) {
        val recorder = recorder(Camera())
        recorder.begin(sound = true, video = false)
        recorder.hold(true)
        assertFalse("a conversation does not stop it", recording.value!!.paused)
        meetings.pause()
        recorder.hold(false)
        assertTrue("the user paused it", recording.value!!.paused)
        lost = true
        recorder.hold(false)
        assertFalse(recording.value!!.paused)
    }

    @Test
    fun `writing along ends before the phone is full`() = runTest(UnconfinedTestDispatcher()) {
        val recorder = recorder(Camera())
        recorder.write()
        assertFalse(recorder.full())
        every { files.room() } returns 100L * 1024 * 1024
        assertTrue(recorder.full())
    }

    @Test
    fun `writing along makes room for a conversation and for a recording`() = runTest(UnconfinedTestDispatcher()) {
        val recorder = recorder(Camera())
        recorder.write()
        verify { meetings.record(textOnly = true) }
        assertTrue(recorder.writing && recorder.withSound && !recorder.on)
        recorder.hold(true)
        assertTrue(recording.value!!.paused)
        recorder.hold(false)
        assertFalse(recording.value!!.paused)
        meetings.pause()
        recorder.hold(true)
        recorder.hold(false)
        assertTrue("what the user paused stays paused", recording.value!!.paused)
        recorder.begin(sound = true, video = false)
        verify(exactly = 1) { meetings.stop(discard = false, video = null) }
        assertTrue(recorder.on && !recorder.writing)
        assertEquals("nobody but the recorder ended it", 0, ends)
    }

    @Test
    fun `it ends when the user stops it in the meetings`() = runTest(UnconfinedTestDispatcher()) {
        val camera = Camera()
        val recorder = recorder(camera)
        recorder.begin(sound = true, video = true)
        val id = recording.value!!.id
        recording.value = null
        assertFalse(recorder.on || camera.filming)
        verify { meetings.finish(id, 400) }
        assertEquals(1, ends)
    }

    @Test
    fun `a full phone ends the video and keeps it`() = runTest(UnconfinedTestDispatcher()) {
        val camera = Camera()
        val recorder = recorder(camera)
        recorder.begin(sound = false, video = true)
        camera.ended()
        assertFalse(recorder.on)
        verify { meetings.finish(any(), null) }
        every { files.room() } returns 1000
        assertTrue(runCatching { recorder.begin(sound = true, video = false) }.exceptionOrNull() is EarsRecorder.NoRoom)
        verify(exactly = 0) { meetings.record(any()) }
    }

    @Test
    fun `without a camera nothing stays behind`() = runTest(UnconfinedTestDispatcher()) {
        val recorder = recorder(Camera(broken = true))
        assertNotNull(runCatching { recorder.begin(sound = false, video = true) }.exceptionOrNull())
        assertFalse(recorder.on)
        assertEquals(emptyList<Meeting>(), files.meetings.value)
    }

    @Test
    fun `deleted recordings come back for a day`() {
        val files = MeetingFiles(File(folder.root, "other"))
        val first = Meeting(newMeetingId(), "First", 1).also(files::save)
        val second = Meeting(newMeetingId(), "Second", 2).also(files::save)
        files.wav(second.id).writeText("sound")
        files.throwAway(first.id, now = 1_000)
        files.throwAway(second.id, now = 2_000)
        assertEquals(emptyList<Meeting>(), files.meetings.value)
        assertEquals(2, files.thrownAway.value)
        assertEquals("the last one first", second, files.bringBack(now = 3_000))
        assertTrue(files.wav(second.id).isFile)
        assertEquals(listOf(second), files.meetings.value)
        assertEquals("the same after a restart", listOf(second), MeetingFiles(File(folder.root, "other")).meetings.value)
        assertNull("too late", files.bringBack(now = 1_000 + BIN_MS))
        assertEquals(0, files.thrownAway.value)
        assertEquals(emptyList<String>(), File(folder.root, "other-bin").list().orEmpty().toList())
    }
}
