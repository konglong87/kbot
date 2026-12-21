package com.konglong.kbot.core.realtime

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RealtimeProviderTest {
    @Test
    fun requestRedactsCredentialAndProviderRejectsUnsupportedQwenConfiguration() {
        val secret = "st-private-test-value"
        val request = RealtimeCallRequest("workspace-1", secret, emptyList())

        assertFalse(request.toString().contains(secret))
        assertTrue(QwenWebSocketProvider().supports(request))
        val provider = QwenWebSocketProvider()
        assertFalse(provider.supports(RealtimeCallRequest("bad.id", secret, emptyList())))
        assertFalse(provider.supports(RealtimeCallRequest("workspace-1", "sk-long-lived", emptyList())))
        val session = provider.create(request)
        assertTrue(session.capabilities.audioInput && session.capabilities.audioOutput)
        assertTrue(session.capabilities.screenContext && session.capabilities.visualFrames)
        assertTrue(session.capabilities.functionCalls)
        session.close()
    }

    @Test
    fun cancelledFakeSessionCanBeClosedWithoutNetworkOrAudio() = runTest {
        var closed = false
        val runtime = object : RealtimeCallRuntime {
            override val trace: (String) -> Unit = {}
            override val createPcmAudio: (suspend () -> DuplexAudio)? = null
            override val executeTool: suspend (CallEvent.ToolCall) -> String = { "unused" }
        }
        val session = object : RealtimeCallSession {
            override val capabilities = RealtimeCallCapabilities(true, true, false, false, false)
            override suspend fun run(runtime: RealtimeCallRuntime, report: (CallPhase) -> Unit) {
                report(CallPhase.CONNECTING)
                awaitCancellation()
            }
            override fun invalidateScreen() = Unit
            override fun sendVisualFrame(jpeg: ByteArray) = Unit
            override fun sendScreenContext(revision: Long, text: String) = Unit
            override fun setScreenContextDeliveredListener(listener: (Long) -> Unit) = Unit
            override fun close() { closed = true }
        }

        val job = launch { session.run(runtime) {} }
        runCurrent()
        job.cancel()
        job.join()
        session.close()

        assertTrue(closed)
    }

    @Test
    fun fakeProviderExercisesSessionLifecycleWithoutNetworkOrAudio() = runTest {
        val trace = mutableListOf<String>()
        val phases = mutableListOf<CallPhase>()
        var closed = false
        var deliveredRevision = -1L
        var executed = ""
        val runtime = object : RealtimeCallRuntime {
            override val trace: (String) -> Unit = { trace += it }
            override val createPcmAudio: (suspend () -> DuplexAudio)? = null
            override val executeTool: suspend (CallEvent.ToolCall) -> String = { executed = it.name; "ok" }
        }
        val fake = object : RealtimeCallProvider {
            override val id = "fake-test"
            override fun supports(request: RealtimeCallRequest) = request.workspaceId == "test"
            override fun create(request: RealtimeCallRequest): RealtimeCallSession {
                check(supports(request))
                return object : RealtimeCallSession {
                    override val capabilities = RealtimeCallCapabilities(true, true, true, true, true)
                    private var listener: (Long) -> Unit = {}
                    override suspend fun run(runtime: RealtimeCallRuntime, report: (CallPhase) -> Unit) {
                        report(CallPhase.CONNECTING)
                        runtime.trace("fake=open")
                        listener(7)
                        runtime.executeTool(CallEvent.ToolCall("call-1", "response-1", "read_screen", "{}"))
                        report(CallPhase.LISTENING)
                    }
                    override fun invalidateScreen() = Unit
                    override fun sendVisualFrame(jpeg: ByteArray) = Unit
                    override fun sendScreenContext(revision: Long, text: String) = Unit
                    override fun setScreenContextDeliveredListener(listener: (Long) -> Unit) { this.listener = listener }
                    override fun close() { closed = true }
                }
            }
        }

        assertTrue(fake.supports(RealtimeCallRequest("test", "fake-token", emptyList())))
        assertFalse(fake.supports(RealtimeCallRequest("other", "fake-token", emptyList())))
        val session = fake.create(RealtimeCallRequest("test", "fake-token", emptyList()))
        session.setScreenContextDeliveredListener { deliveredRevision = it }
        session.run(runtime) { phases += it }
        session.close()

        assertEquals(listOf(CallPhase.CONNECTING, CallPhase.LISTENING), phases)
        assertEquals(7L, deliveredRevision)
        assertEquals("read_screen", executed)
        assertEquals(listOf("fake=open"), trace)
        assertTrue(closed)
    }
}
