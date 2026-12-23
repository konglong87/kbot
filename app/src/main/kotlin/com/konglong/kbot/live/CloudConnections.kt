package com.konglong.kbot.live

import com.konglong.kbot.core.realtime.*
import kotlinx.coroutines.*

/** One retry budget per call. Only the dispatch gate (including its duplicate history) survives a reconnect. */
internal class CloudConnections(
    private val provider: RealtimeCallProvider,
    private val request: suspend () -> RealtimeCallRequest,
    private val audio: (suspend () -> DuplexAudio)?,
    private val screen: (suspend (RealtimeCallSession) -> Unit)?,
    private val dispatch: ToolDispatchGate,
    private val log: (String) -> Unit,
    private val retry: ReconnectPolicy = ReconnectPolicy(),
    private val seen: SeenScreen = SeenScreen(),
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
        seen.reset() // A new connection starts with an empty model context.
        val owner = currentCoroutineContext().job
        if (screen != null) session.setScreenContextDeliveredListener(seen::delivered)
        val monitor = screen?.let { stream -> launch { stream(session) } }
        val runtime = object : RealtimeCallRuntime {
            override val trace = log
            override val createPcmAudio = audio
            override val executeTool: suspend (CallEvent.ToolCall) -> String = { call ->
                owner.ensureActive()
                currentCoroutineContext().ensureActive()
                if (screen == null || config.functions.none { it.name == call.name }) {
                    ToolDispatchResult(ToolDispatchStatus.REJECTED).toAgentMessage()
                } else dispatch.dispatch(RealtimeToolRequest(call.callId, call.name, call.arguments)).toAgentMessage()
            }
        }
        try {
            session.run(runtime, report)
        } finally {
            monitor?.cancel() // coroutineScope joins the monitor before use{} closes the session, even on cancellation.
            seen.reset()
            log("connection=ending provider=${provider.id}")
        }
    }
}

private fun ToolDispatchResult.toAgentMessage(): String = when (status) {
    ToolDispatchStatus.EXECUTED -> detail
    ToolDispatchStatus.DUPLICATE -> "Duplicate call id; action was not repeated."
    ToolDispatchStatus.CANCELLED -> "Action was interrupted; its outcome may be uncertain. Read current screen before continuing."
    ToolDispatchStatus.REJECTED -> "Tool rejected or failed safely. Do not retry automatically."
}
