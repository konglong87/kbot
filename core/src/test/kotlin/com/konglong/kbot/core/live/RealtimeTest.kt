package com.konglong.kbot.core.live

import com.konglong.kbot.core.screen.Bounds
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class RealtimeTest {
    private val changes = MutableStateFlow(0L)
    private val engine = ScreenContextEngine(changes)

    @Test fun followCoalescesBurstsCancelsStaleReadsAndDoesNotPoll() = runTest {
        var reads = 0
        val emitted = mutableListOf<Pair<Long, Int?>>()
        val job = launch {
            engine.follow({
                val sample = ++reads
                if (sample == 1) delay(500)
                if (sample == 3) error("window lost")
                sample
            }) { version, value -> emitted.add(version to value) }
        }
        advanceTimeBy(150)
        repeat(100) { changes.value++; advanceTimeBy(5) }
        advanceTimeBy(2_000)
        assertEquals(2, reads)
        assertEquals(listOf<Pair<Long, Int?>>(100L to 2), emitted)
        changes.value++
        advanceTimeBy(150)
        assertNull(emitted.last().second)
        job.cancelAndJoin()
        changes.value++
        advanceUntilIdle()
        assertEquals(3, reads)
    }

    @Test fun synchronousBurstBeforeSubscriptionWakesOnce() = runTest {
        val revision = engine.revision
        repeat(100) { changes.value++ }
        var reads = 0
        val result = engine.awaitVerified(revision, { ++reads }) { true }
        assertEquals(2, result)
        assertTrue(currentTime < 240)
    }

    @Test fun missingEventAndTransientWindowRequireTwoPositiveReads() = runTest {
        val samples = ArrayDeque(listOf(-1, 1, 0, 1, 1))
        val result = engine.awaitVerified(engine.revision, { samples.removeFirst().also { check(it != -1) } }) { it == 1 }
        assertEquals(1, result)
        assertTrue(samples.isEmpty())
    }

    @Test fun eventsAloneCannotProveSuccess() = runTest {
        val result = engine.awaitVerified(engine.revision, { changes.value++; false }) { it }
        assertNull(result)
        assertTrue(currentTime <= 2500)
    }

    @Test fun interruptDuringWaitPreventsReads() = runTest {
        var reads = 0
        val job = launch { engine.awaitVerified(engine.revision, { ++reads }) { true } }
        runCurrent()
        job.cancelAndJoin()
        changes.value++
        advanceUntilIdle()
        assertEquals(0, reads)
    }

    @Test fun stopsReplacementAndCloseInvalidateOldFinals() = runTest {
        var clicks = 0
        val target = object : LiveTarget {
            override suspend fun locate() = SwitchAnchor(Bounds(0, 0, 2, 2), "mock", clicks > 0)
            override suspend fun change(anchor: SwitchAnchor, beforeDispatch: () -> Unit): Boolean {
                beforeDispatch()
                clicks++
                return true
            }
        }
        val session = LocalRealtimeSession(LiveCoordinator(this, target, { currentTime }))
        val turn = session.beginInput()
        val replace = session.beginInput()
        val command = LiveIntent.Set(true, false)
        assertFalse(session.submit(turn, command))
        assertTrue(session.submit(replace, command))
        assertFalse(session.submit(replace, command))
        runCurrent()
        assertEquals(LivePhase.PENDING, session.state.value.phase)
        val late = session.beginInput()
        session.interrupt()
        assertFalse(session.submit(late, command))
        val last = session.beginInput()
        session.close()
        assertFalse(session.submit(last, command))
        advanceUntilIdle()
        assertEquals(0, clicks)
    }
}
