package com.konglong.kbot.live

import com.konglong.kbot.core.realtime.*
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicLong

/** One retry budget per call. Only the dispatch gate (including its duplicate history) survives a reconnect. */
internal class CloudConnections(
    private val provider: RealtimeCallProvider,
    private val request: suspend () -> RealtimeCallRequest,
    private val audio: (suspend () -> DuplexAudio)?,
    private val screen: (suspend (RealtimeCallSession) -> Unit)?,
    private val dispatch: ToolDispatchGate,
    private val log: (String) -> Unit,
    private val retry: ReconnectPolicy = ReconnectPolicy(),
) {
    suspend fun run(report: (CallPhase) -> Unit) {
        while (true) {
            currentCoroutineContext().ensureActive()
            try {
                val config = request()
                if (!provider.supports(config) || (screen == null && config.functions.isNotEmpty())) {
                    throw CallFailure(CallIssue.PROTOCOL)
                }
                provider.create(config).use { attempt(it, config, report) }
                return
            } catch (e: CallFailure) {
                currentCoroutineContext().ensureActive()
                if (e.issue != CallIssue.NETWORK && e.issue != CallIssue.TIMEOUT) throw e
                val wait = retry.nextDelayMs() ?: throw e
                report(CallPhase.CONNECTING)
                log("reconnect=scheduled provider=${provider.id} attempt=${retry.attemptCount} delayMs=$wait replay=false")
                delay(wait)
            }
        }
    }

    private suspend fun attempt(session: RealtimeCallSession, config: RealtimeCallRequest, report: (CallPhase) -> Unit) = coroutineScope {
        val caps = session.capabilities
        if (!caps.audioInput || !caps.audioOutput || (screen != null && (!caps.screenContext || !caps.visualFrames)) ||
            (config.functions.isNotEmpty() && !caps.functionCalls)) throw CallFailure(CallIssue.PROTOCOL)
        val revision = AtomicLong(NO_SCREEN)
        val owner = currentCoroutineContext().job
        if (screen != null) session.setScreenContextDeliveredListener(revision::set)
        val monitor = screen?.let { stream -> launch { stream(session) } }
        val runtime = object : RealtimeCallRuntime {
            override val trace = log
            override val createPcmAudio = audio
            override val executeTool: suspend (CallEvent.ToolCall) -> String = { call ->
                owner.ensureActive()
                currentCoroutineContext().ensureActive()
                val seen = revision.get()
                if (screen == null || seen < 0 || config.functions.none { it.name == call.name }) {
                    ToolDispatchResult(ToolDispatchStatus.REJECTED).toAgentMessage()
                } else dispatch.dispatch(RealtimeToolRequest(call.callId, seen, call.name, call.arguments)).toAgentMessage()
            }
        }
        try {
            session.run(runtime, report)
        } finally {
            revision.set(NO_SCREEN)
            monitor?.cancel() // coroutineScope joins the monitor before use{} closes the session, even on cancellation.
            log("connection=ending provider=${provider.id}")
        }
    }

    private companion object { const val NO_SCREEN = -1L }
}

private fun ToolDispatchResult.toAgentMessage(): String = when (status) {
    ToolDispatchStatus.EXECUTED -> detail
    ToolDispatchStatus.EXECUTED_SCREEN_CHANGED -> "Action may have completed, but the screen changed during verification. Read the current screen; do not repeat automatically."
    ToolDispatchStatus.DUPLICATE -> "Duplicate call id; action was not repeated."
    ToolDispatchStatus.STALE_SCREEN -> "Screen changed since the latest shared context. Read current screen; do not retry this action."
    ToolDispatchStatus.CANCELLED -> "Action was interrupted; its outcome may be uncertain. Read current screen before continuing."
    ToolDispatchStatus.REJECTED -> "Tool rejected or failed safely. Do not retry automatically."
}
