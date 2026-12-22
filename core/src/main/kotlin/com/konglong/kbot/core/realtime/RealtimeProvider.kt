package com.konglong.kbot.core.realtime

import com.konglong.kbot.core.metrics.RealtimeMetricsRecorder
import java.io.Closeable

/** In-memory provider request. Its string form deliberately never reveals credential material. */
class RealtimeCallRequest(
    val workspaceId: String,
    val credential: String,
    functions: List<RealtimeFunction>,
) {
    val functions: List<RealtimeFunction> = functions.toList()

    override fun toString() = "RealtimeCallRequest(workspaceId=$workspaceId, credential=[REDACTED], functions=${functions.size})"
}

/** App-owned capabilities handed to a provider session; providers do not own phone tools. */
interface RealtimeCallRuntime {
    val trace: (String) -> Unit
    val createPcmAudio: (suspend () -> DuplexAudio)?
    val executeTool: suspend (CallEvent.ToolCall) -> String
}

data class RealtimeCallCapabilities(
    val audioInput: Boolean,
    val audioOutput: Boolean,
    val screenContext: Boolean,
    val visualFrames: Boolean,
    val functionCalls: Boolean,
)

/** Semantic call boundary. A provider may map screen input to WSS events or WebRTC tracks/DataChannel. */
interface RealtimeCallSession : Closeable {
    val capabilities: RealtimeCallCapabilities
    suspend fun run(runtime: RealtimeCallRuntime, report: (CallPhase) -> Unit)
    fun invalidateScreen()
    fun sendVisualFrame(jpeg: ByteArray)
    fun sendScreenContext(revision: Long, text: String)
    fun setScreenContextDeliveredListener(listener: (Long) -> Unit)
}

/** Creates a single-use session; request credentials must never be logged or persisted by providers. */
interface RealtimeCallProvider {
    val id: String
    fun supports(request: RealtimeCallRequest): Boolean
    fun create(request: RealtimeCallRequest): RealtimeCallSession
}

/** Existing WSS provider. Its wire protocol remains encapsulated by QwenCall. */
class QwenWebSocketProvider : RealtimeCallProvider {
    override val id = PROVIDER_ID

    override fun supports(request: RealtimeCallRequest): Boolean =
        QwenCall.validWorkspace(request.workspaceId) && QwenCall.validTemporaryToken(request.credential)

    override fun create(request: RealtimeCallRequest): RealtimeCallSession {
        require(supports(request)) { "Unsupported Qwen WebSocket call request" }
        return QwenWebSocketSession(QwenCall(request.workspaceId, request.credential, request.functions))
    }

    private class QwenWebSocketSession(private val transport: QwenCall) : RealtimeCallSession {
        override val capabilities = RealtimeCallCapabilities(
            audioInput = true,
            audioOutput = true,
            screenContext = true,
            visualFrames = true,
            functionCalls = true,
        )

        override suspend fun run(runtime: RealtimeCallRuntime, report: (CallPhase) -> Unit) {
            val createAudio = runtime.createPcmAudio ?: throw CallFailure(CallIssue.AUDIO)
            DuplexCall(
                transport = transport,
                createAudio = createAudio,
                trace = runtime.trace,
                executeTool = runtime.executeTool,
                metrics = RealtimeMetricsRecorder(::monotonicMs),
            ).run(report)
        }

        override fun invalidateScreen() = transport.invalidateScreen()
        override fun sendVisualFrame(jpeg: ByteArray) = transport.sendVisualFrame(jpeg)
        override fun sendScreenContext(revision: Long, text: String) = transport.sendScreenContext(revision, text)
        override fun setScreenContextDeliveredListener(listener: (Long) -> Unit) =
            transport.setScreenContextDeliveredListener(listener)

        override fun close() = transport.close()
    }

    private companion object { const val PROVIDER_ID = "qwen-websocket" }
}
