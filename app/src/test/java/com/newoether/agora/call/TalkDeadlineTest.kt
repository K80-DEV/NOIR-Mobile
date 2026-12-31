package com.newoether.agora.call

import java.io.IOException
import java.util.concurrent.Executors
import org.junit.Assert.assertTrue
import org.junit.Test

/** The hard deadline must give up on the clock, not on the job's cooperation. */
class TalkDeadlineTest {
    @Test
    fun aJobStuckPastItsDeadlineStillGetsCutLoose() {
        val pool = Executors.newSingleThreadExecutor()
        val began = System.nanoTime()
        val wrong = runCatching { withHardDeadline(pool, 1, 1) { Thread.sleep(60_000) } }.exceptionOrNull()
        val elapsedMillis = (System.nanoTime() - began) / 1_000_000
        pool.shutdownNow()
        assertTrue("should have given up with an IOException, got $wrong", wrong is IOException)
        assertTrue("gave up after ${elapsedMillis}ms; the 2s deadline should fire long before the 60s jam", elapsedMillis < 15_000)
    }

    /** Android turns every other kind into an empty answer. */
    @Test
    fun theOtherAppLearnsWhatWentWrong() {
        val wrong = runCatching { handshake { throw IOException("NOIR is busy") } }.exceptionOrNull()
        assertTrue("got $wrong", wrong is IllegalStateException && wrong.message == "NOIR is busy")
        assertTrue(runCatching { handshake { throw SecurityException("no") } }.exceptionOrNull() is SecurityException)
    }

    @Test
    fun aJobThatFinishesReturnsItsAnswer() {
        val pool = Executors.newSingleThreadExecutor()
        val answer = withHardDeadline(pool, 5, 2) { 42 }
        pool.shutdownNow()
        assertTrue("expected 42, got $answer", answer == 42)
    }
}