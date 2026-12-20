package com.konglong.kbot.core.realtime

import com.konglong.kbot.core.screen.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class AgentFoundationTest {
    private fun snapshot(vararg nodes: UiNode, pkg: String = "com.example.shop") = ScreenSnapshot(
        DisplayTarget.Main, pkg, 400, 800, nodes.toList(), "MODEL TEXT MUST NOT ESCAPE", 1,
    )

    @Test fun screenProjectionRequiresPerCallConsentBoundsContentAndRevisions() {
        val consent = ScreenShareConsent.grantForCurrentCall()
        val projector = ScreenContextProjector(maxNodes = 2, maxChars = 300)
        val screen = snapshot(
            UiNode(1, null, "TextView", text = "Blue phone", bounds = Bounds(1, 2, 90, 30), clickable = true),
            UiNode(2, null, "EditText", text = "private draft", hint = "Search", bounds = Bounds(0, 40, 200, 90), editable = true),
            UiNode(3, null, "Button", text = "Outside", bounds = Bounds(0, 900, 30, 950), clickable = true),
        )
        val frame = checkNotNull(projector.project(8, screen, consent))
        assertEquals(8, frame.revision)
        assertTrue("Blue phone" in frame.content)
        assertTrue("[input value hidden]" in frame.content)
        assertFalse("private draft" in frame.content)
        assertFalse("MODEL TEXT MUST NOT ESCAPE" in frame.content)
        assertFalse("Outside" in frame.content)
        assertEquals(frame.digest, projector.project(9, screen, consent)?.digest)
        assertFalse(projector.allowsVisualFrame(screen, consent))
        consent.revoke()
        assertNull(projector.project(10, screen, consent))
        assertFalse(projector.allowsVisualFrame(screen, consent))
    }

    @Test fun sensitiveSurfacesFailClosedAndPersonalPatternsAreRedacted() {
        val consent = ScreenShareConsent.grantForCurrentCall()
        val projector = ScreenContextProjector()
        assertNull(projector.project(1, snapshot(UiNode(1, null, "TextView", text = "安全码", bounds = Bounds(0, 0, 10, 10))), consent))
        assertNull(projector.project(1, snapshot(pkg = "com.example.wallet.app"), consent))
        val passwordPage = snapshot(UiNode(9, null, "PasswordEditText", text = "must hide", hint = "", bounds = Bounds(0, 0, 30, 30), editable = true))
        assertNull(projector.sanitizeForTools(passwordPage, consent))
        val frame = checkNotNull(projector.project(2, snapshot(
            UiNode(1, null, "TextView", text = "hello a@example.org", bounds = Bounds(0, 0, 30, 30), clickable = true),
            UiNode(2, null, "TextView", text = "13800138000", bounds = Bounds(0, 40, 30, 70), clickable = true),
            UiNode(3, null, "TextView", text = "123456", bounds = Bounds(0, 80, 30, 110), clickable = true),
        ), consent))
        assertFalse("a@example.org" in frame.content)
        assertFalse("13800138000" in frame.content)
        assertFalse("123456" in frame.content)
        assertFalse(projector.allowsVisualFrame(snapshot(UiNode(4, null, "TextView", text = "Pay 1234567890123456",
            bounds = Bounds(0, 0, 30, 30), clickable = true)), consent))
    }

    @Test fun toolGateRejectsStaleAndDuplicateCallsAndRevalidatesAfterExecution() = runTest {
        var revision = 4L
        var runs = 0
        val gate = ToolDispatchGate({ revision }, RealtimeToolExecutor { runs++; "ok" }, setOf("tap"))
        val request = RealtimeToolRequest("call-1", 4, "tap", "node=7")
        assertEquals(ToolDispatchStatus.EXECUTED, gate.dispatch(request).status)
        assertEquals(ToolDispatchStatus.DUPLICATE, gate.dispatch(request).status)
        assertEquals(ToolDispatchStatus.REJECTED, gate.dispatch(request.copy(id = "x", name = "delete")).status)
        assertEquals(ToolDispatchStatus.STALE_SCREEN, gate.dispatch(request.copy(id = "stale", screenRevision = 3)).status)
        val changing = ToolDispatchGate({ revision }, RealtimeToolExecutor {
            revision++
            "clicked"
        }, setOf("tap"))
        assertEquals(ToolDispatchStatus.EXECUTED_SCREEN_CHANGED, changing.dispatch(request.copy(id = "race")).status)
        assertEquals(1, runs)
    }

    @Test fun reconnectPolicyCapsAttemptsNeverReplaysAndResetsAfterSuccess() {
        val policy = ReconnectPolicy(baseMs = 100, maximumMs = 250, maxAttempts = 4) { it }
        assertEquals(listOf(100L, 200L, 250L, 250L), List(4) { policy.nextDelayMs() })
        assertNull(policy.nextDelayMs())
        assertEquals(4, policy.attemptCount)
        policy.reset()
        assertEquals(100L, policy.nextDelayMs())
    }

    @Test fun interruptionAdvancesEpochWithoutWaitingForActiveTool() = runTest {
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val gate = ToolDispatchGate({ 1 }, RealtimeToolExecutor {
            entered.complete(Unit)
            finish.await()
            "done"
        }, setOf("tap"))
        val job = launch { gate.dispatch(RealtimeToolRequest("slow", 1, "tap", "")) }
        entered.await()
        gate.interrupt()
        finish.complete(Unit)
        job.join()
        assertEquals(ToolDispatchStatus.DUPLICATE,
            gate.dispatch(RealtimeToolRequest("slow", 1, "tap", "")).status)
    }
}
