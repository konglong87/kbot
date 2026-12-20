package com.konglong.kbot.core.realtime

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackGateTest {
    private var pauses = 0
    private var resumes = 0
    private fun CoroutineScope.gate() = PlaybackGate(this, { pauses++ }, { resumes++ }, {})

    @Test fun pauseClockStartsAtFirstFrameOfUnbrokenSpeech() = runTest {
        val logs = mutableListOf<String>()
        val gate = PlaybackGate(this, {}, {}, logs::add, { currentTime })
        gate.observe(true, true)
        advanceTimeBy(20)
        gate.observe(false, true)
        advanceTimeBy(200)
        repeat(3) { gate.observe(true, true); advanceTimeBy(20) }
        assertEquals("barge=local_pause afterVadMs=40", logs.single())
    }

    @Test fun briefNoiseAndSpeechWhileIdleDontPause() = runTest {
        val gate = gate()
        repeat(20) { gate.observe(true, false) }
        repeat(2) { gate.observe(true, true) }
        gate.observe(false, true)
        repeat(2) { gate.observe(true, true) }
        assertEquals(0, pauses)
    }

    @Test fun falseAlarmResumesOnceAndRequiresQuietToRearm() = runTest {
        val gate = gate()
        repeat(3) { gate.observe(true, true) }
        assertTrue(gate.paused)
        advanceTimeBy(2_000)
        assertEquals(0, resumes) // Still speech: never resume over the user.
        repeat(9) { gate.observe(false, true); advanceTimeBy(20) }
        gate.observe(false, true)
        assertTrue(gate.paused)
        advanceTimeBy(599)
        assertEquals(0, resumes)
        advanceTimeBy(1)
        runCurrent()
        assertFalse(gate.paused)
        repeat(3) { gate.observe(true, true) }
        assertEquals(2, pauses)
        assertEquals(1, resumes)
    }

    @Test fun renewedSpeechCancelsFalseAlarmResumeDeadline() = runTest {
        val gate = gate()
        repeat(3) { gate.observe(true, true) }
        repeat(10) { gate.observe(false, true); advanceTimeBy(20) }
        advanceTimeBy(300)
        gate.observe(true, true)
        advanceTimeBy(2_000)
        assertTrue(gate.paused)
        assertEquals(0, resumes)
        repeat(10) { gate.observe(false, true); advanceTimeBy(20) }
        advanceTimeBy(600)
        runCurrent()
        assertFalse(gate.paused)
        assertEquals(1, resumes)
    }

    @Test fun cloudConfirmationInvalidatesOldTimerEvenDuringNextReply() = runTest {
        val gate = gate()
        repeat(3) { gate.observe(true, true) }
        repeat(3) { gate.observe(false, true) }
        advanceTimeBy(300)
        gate.reset()
        repeat(3) { gate.observe(true, true) }
        advanceTimeBy(900)
        assertTrue(gate.paused)
        assertEquals(0, resumes)
        gate.reset()
        advanceUntilIdle()
        assertEquals(0, resumes)
    }

    @Test fun hangupPreventsDelayedResume() = runTest {
        val scope = CoroutineScope(coroutineContext + Job())
        val gate = scope.gate()
        repeat(3) { gate.observe(true, true) }
        scope.cancel()
        advanceUntilIdle()
        assertEquals(0, resumes)
    }
}
