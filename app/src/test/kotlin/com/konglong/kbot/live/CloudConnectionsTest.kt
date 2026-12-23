package com.konglong.kbot.live

import com.konglong.kbot.core.realtime.*
import com.konglong.kbot.core.screen.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.JsonObject
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class CloudConnectionsTest {
    private val events = mutableListOf<String>()
    private var attempts = 0
    private var calls = 0
    private val seen = SeenScreen()
    private val page = ScreenSnapshot(DisplayTarget.Main, "com.example", 100, 100, emptyList(), "", 0)
    private var caps = RealtimeCallCapabilities(true, true, true, true, true)
    private val tool = CallEvent.ToolCall("c1", "response", "tap", "{}")
    private fun runner(body: suspend (RealtimeCallRuntime, (Long) -> Unit) -> Unit): CloudConnections {
        val provider = object : RealtimeCallProvider {
            override val id = "test"
            override fun supports(request: RealtimeCallRequest) = true
            override fun create(request: RealtimeCallRequest) = object : RealtimeCallSession {
                init { events += "create${++attempts}" }
                override val capabilities = caps
                private var delivered: (Long) -> Unit = {}
                override fun setScreenContextDeliveredListener(listener: (Long) -> Unit) { delivered = listener }
                override fun sendVisualFrame(jpeg: ByteArray) = Unit
                override fun sendScreenContext(revision: Long, text: String) = Unit
                override fun invalidateScreen() = Unit
                override suspend fun run(runtime: RealtimeCallRuntime, report: (CallPhase) -> Unit) {
                    yield()
                    body(runtime, delivered)
                }
                override fun close() { events += "close" }
            }
        }
        return CloudConnections(provider, { RealtimeCallRequest("test", "fake", listOf(
            RealtimeFunction("tap", "tap", JsonObject(emptyMap())))) }, null, {
            try { awaitCancellation() } finally { events += "stop" }
        }, ToolDispatchGate({ calls++; "ok" }, setOf("tap")), {}, ReconnectPolicy(maxAttempts = 1) { it }, seen)
    }

    @Test fun disconnectStopsMonitorAndClosesBeforeBackoffWithoutReusingScreenOrTool() = runTest {
        val run = runner { runtime, delivered ->
            assertNull(seen.current, "新连接里模型还没看过屏幕")
            seen.offer(7, page)
            delivered(7)
            assertSame(page, seen.current)
            if (attempts == 1) {
                assertEquals("ok", runtime.executeTool(tool))
                throw CallFailure(CallIssue.NETWORK)
            }
            assertNotEquals("ok", runtime.executeTool(tool))
        }
        run.run { assertEquals(listOf("create1", "stop", "close"), events) }
        assertEquals(1, calls)
        assertEquals(listOf("create1", "stop", "close", "create2", "stop", "close"), events)
    }

    @Test fun capabilityMismatchClosesBeforeStartingScreen() = runTest {
        caps = caps.copy(visualFrames = false)
        val ex = assertFailsWith<CallFailure> { runner { _, _ -> fail() }.run {} }
        assertEquals(CallIssue.PROTOCOL, ex.issue)
        assertEquals(listOf("create1", "close"), events)
    }

    @Test fun authAndCancellationReleaseOnceWithoutRetry() = runTest {
        assertFailsWith<CallFailure> { runner { _, _ -> throw CallFailure(CallIssue.AUTH) }.run {} }
        val job = launch { runner { _, _ -> awaitCancellation() }.run {} }
        runCurrent()
        job.cancelAndJoin()
        assertEquals(listOf("create1", "stop", "close", "create2", "stop", "close"), events)
    }
}

// Fault injection stays provider-owned so retry rules can be tested without a device or internet.
@OptIn(ExperimentalCoroutinesApi::class)
class CloudConnectionsFaultInjectionTest {
    @Test fun authFailureDoesNotRetry() = runTest {
        var created = 0
        val provider = object : RealtimeCallProvider {
            override val id = "fault-auth"
            override fun supports(request: RealtimeCallRequest) = true
            override fun create(request: RealtimeCallRequest): RealtimeCallSession {
                created++
                return object : RealtimeCallSession {
                    override val capabilities = RealtimeCallCapabilities(true, true, true, true, true)
                    override suspend fun run(runtime: RealtimeCallRuntime, report: (CallPhase) -> Unit) { throw CallFailure(CallIssue.AUTH) }
                    override fun invalidateScreen() = Unit
                    override fun sendVisualFrame(jpeg: ByteArray) = Unit
                    override fun sendScreenContext(revision: Long, text: String) = Unit
                    override fun setScreenContextDeliveredListener(listener: (Long) -> Unit) = Unit
                    override fun close() = Unit
                }
            }
        }
        val result = assertFailsWith<CallFailure> {
            CloudConnections(provider, { RealtimeCallRequest("w", "t", emptyList()) }, null, null, ToolDispatchGate({ "" }, emptySet()), {}, ReconnectPolicy(maxAttempts = 6) { 0 }).run {}
        }
        assertEquals(CallIssue.AUTH, result.issue)
        assertEquals(1, created)
    }

    @Test fun timeoutRetriesAtMostSixTimesAndStops() = runTest {
        var created = 0
        val provider = object : RealtimeCallProvider {
            override val id = "fault-timeout"
            override fun supports(request: RealtimeCallRequest) = true
            override fun create(request: RealtimeCallRequest): RealtimeCallSession {
                created++
                return object : RealtimeCallSession {
                    override val capabilities = RealtimeCallCapabilities(true, true, true, true, true)
                    override suspend fun run(runtime: RealtimeCallRuntime, report: (CallPhase) -> Unit) { throw CallFailure(CallIssue.TIMEOUT) }
                    override fun invalidateScreen() = Unit
                    override fun sendVisualFrame(jpeg: ByteArray) = Unit
                    override fun sendScreenContext(revision: Long, text: String) = Unit
                    override fun setScreenContextDeliveredListener(listener: (Long) -> Unit) = Unit
                    override fun close() = Unit
                }
            }
        }
        assertFailsWith<CallFailure> {
            CloudConnections(provider, { RealtimeCallRequest("w", "t", emptyList()) }, null, null, ToolDispatchGate({ "" }, emptySet()), {}, ReconnectPolicy(maxAttempts = 6) { 0 }).run {}
        }
        assertEquals(7, created)
    }
}
