package com.newoether.agora.viewmodel

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingCheckpointGateTest {

    @Test
    fun firstSnapshotIsImmediate_thenPeriodic() {
        val gate = StreamingCheckpointGate(intervalMs = 1_000)

        assertTrue(gate.shouldCheckpoint(nowMs = 5_000))
        assertFalse(gate.shouldCheckpoint(nowMs = 5_999))
        assertTrue(gate.shouldCheckpoint(nowMs = 6_000))
    }

    @Test
    fun forcedBoundaryBypassesThrottleAndStartsNewWindow() {
        val gate = StreamingCheckpointGate(intervalMs = 1_000)

        assertTrue(gate.shouldCheckpoint(nowMs = 1_000))
        assertTrue(gate.shouldCheckpoint(nowMs = 1_100, force = true))
        assertFalse(gate.shouldCheckpoint(nowMs = 2_099))
        assertTrue(gate.shouldCheckpoint(nowMs = 2_100))
    }

    @Test
    fun clockRollbackDoesNotSuppressCheckpoint() {
        val gate = StreamingCheckpointGate(intervalMs = 1_000)

        assertTrue(gate.shouldCheckpoint(nowMs = 10_000))
        assertTrue(gate.shouldCheckpoint(nowMs = 9_000))
    }

    @Test
    fun uiSnapshotsUseTheStandardFiftyMillisecondCadence() {
        val gate = StreamingUiUpdateGate(intervalMs = 50)

        assertTrue(gate.isDue(nowMs = 1_000))
        gate.recordPublished(nowMs = 1_000)
        assertFalse(gate.isDue(nowMs = 1_049))
        assertTrue(gate.isDue(nowMs = 1_050))
    }

    @Test
    fun uiSnapshotGateCanResetAtAProviderRoundBoundary() {
        val gate = StreamingUiUpdateGate(intervalMs = 50)
        gate.recordPublished(nowMs = 1_000)
        gate.reset()

        assertTrue(gate.isDue(nowMs = 1_001))
    }

    @Test
    fun longAndUnseenAnswersUpdateLessOften() {
        var onScreen = true
        val gate = StreamingUiUpdateGate(intervalMs = 80) { onScreen }
        assertTrue(gate.isDue(1_000, 50_000))
        gate.recordPublished(1_000)
        assertTrue(gate.isDue(1_080, 100))
        assertFalse(gate.isDue(1_080, 5_000))
        assertTrue(gate.isDue(1_120, 5_000))
        assertFalse(gate.isDue(1_199, 50_000))
        assertTrue(gate.isDue(1_200, 50_000))
        onScreen = false
        assertFalse(gate.isDue(1_200, 100))
        assertTrue(gate.isDue(1_250, 100))
    }
}
