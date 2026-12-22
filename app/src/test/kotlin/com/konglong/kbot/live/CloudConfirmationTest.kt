package com.konglong.kbot.live

import com.konglong.kbot.core.confirm.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class CloudConfirmationTest {
    private val gate = CloudConfirmation()
    private val proposal = ConfirmationRequest("1", "test", SensitiveKind.DELETE, "test fixture")
    @Test fun timeoutRejectsAndLateClickCannotApproveNextRequest() = runTest {
        val first = async { gate.ask(proposal) }
        advanceTimeBy(44_999)
        assertFalse(first.isCompleted)
        advanceTimeBy(1); runCurrent()
        assertEquals(ConfirmationDecision.DENIED, first.await())
        assertNull(gate.pending.value)
        val second = async { gate.ask(proposal.copy(id = "2")) }
        runCurrent()
        gate.resolve("1", true)
        runCurrent()
        assertFalse(second.isCompleted)
        gate.resolve("2", true)
        assertEquals(ConfirmationDecision.APPROVED, second.await())
    }
    @Test fun cancellationAndHangupClearPendingDecision() = runTest {
        val first = launch { gate.ask(proposal) }
        runCurrent(); first.cancelAndJoin()
        assertNull(gate.pending.value)
        val second = async { gate.ask(proposal) }
        runCurrent(); gate.deny()
        assertEquals(ConfirmationDecision.DENIED, second.await())
        assertNull(gate.pending.value)
    }
}
