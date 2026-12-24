package com.konglong.kbot.core.realtime

import com.konglong.kbot.core.metrics.RealtimeMetricsRecorder
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import java.io.Closeable
import java.io.IOException

internal fun monotonicMs() = System.nanoTime() / 1_000_000L

object CallPcm {
    const val INPUT_HZ = 16_000
    const val OUTPUT_HZ = 24_000
    const val FRAME_MS = 20
    const val INPUT_BYTES = INPUT_HZ * FRAME_MS * 2 / 1000
}

enum class CallPhase { CONNECTING, LISTENING, HEARING, THINKING, REPLYING }
enum class CallIssue { AUTH, NETWORK, PROTOCOL, AUDIO, OVERLOAD, TIMEOUT }
class CallFailure(val issue: CallIssue) : IOException(issue.name)

sealed interface CallEvent {
    data object SpeechStarted : CallEvent
    data object SpeechEnded : CallEvent
    data class Reply(val id: String) : CallEvent
    class Audio(val id: String, val bytes: ByteArray) : CallEvent
    data class Done(val id: String) : CallEvent
    data class ToolCall(val callId: String, val responseId: String, val name: String, val arguments: String) : CallEvent
}

/** 一通电话独占一个连接。open 返回表示服务端已确认音频格式。 */
interface CallTransport : Closeable, CallControl {
    suspend fun open()
    fun send(frame: ByteArray)
    fun sendVisualFrame(jpeg: ByteArray) { throw CallFailure(CallIssue.PROTOCOL) }
    fun sendScreenContext(revision: Long, text: String) { throw CallFailure(CallIssue.PROTOCOL) }
    fun setScreenContextDeliveredListener(listener: (Long) -> Unit) {}
}

interface CallControl {
    suspend fun receive(): CallEvent
    fun cancelReply()
    fun sendToolOutput(callId: String, output: String) { throw CallFailure(CallIssue.PROTOCOL) }
    fun requestResponse() { throw CallFailure(CallIssue.PROTOCOL) }
}

interface DuplexAudio : Closeable {
    /** Monotonic time of the last locally detected voice, or null when there is no local detection. */
    val lastVoiceAt: Long? get() = null
    val capture: Flow<ByteArray>
    /** 可取消，返回时该块已写入系统播放缓冲。 */
    suspend fun play(bytes: ByteArray, onFirstWrite: (() -> Unit)?)
    fun flush()
}

internal interface ReplyPlayback {
    val current: String?
    val streamsAudio: Boolean get() = false
    suspend fun begin(id: String, speechEnd: Long?)
    fun enqueue(chunk: CallEvent.Audio)
    fun finish(id: String)
    suspend fun interrupt()
}

/** 网络收包不等待播放。插话时取消整个旧队列，包括已经被播放器取出的块。 */
private class ReplyPlayer(
    private val scope: CoroutineScope,
    private val audio: DuplexAudio,
    private val clock: () -> Long,
    private val trace: (String) -> Unit,
    private val metrics: RealtimeMetricsRecorder,
) : ReplyPlayback {
    private class Chunk(val bytes: ByteArray, val firstWrite: (() -> Unit)?)
    private var endedAt: Long? = null
    private var opening = false
    private var writer: Job? = null
    private var queue = Channel<Chunk>(QUEUE_LIMIT)
    override var current: String? = null
        private set

    override suspend fun begin(id: String, speechEnd: Long?) {
        if (writer != null) interrupt()
        current = id
        endedAt = speechEnd
        opening = true
        val chunks = Channel<Chunk>(QUEUE_LIMIT)
        queue = chunks
        writer = scope.launch { for (chunk in chunks) audio.play(chunk.bytes, chunk.firstWrite) }
    }

    override fun enqueue(chunk: CallEvent.Audio) {
        if (current != chunk.id) return
        metrics.markFirstAudio() // The turn may speak only after its tools, in a later reply.
        val end = endedAt
        endedAt = null
        val received = clock()
        if (end != null) trace("call=first_audio afterSpeechEventMs=${received - end}")
        val firstWrite: (() -> Unit)? = if (!opening) null else {
            {
                val written = clock()
                metrics.markFirstSpeakerWrite()
                if (end != null) trace("call=first_write afterSpeechEventMs=${written - end} queueMs=${written - received}")
            }
        }
        opening = false
        if (queue.trySend(Chunk(chunk.bytes, firstWrite)).isFailure) throw CallFailure(CallIssue.OVERLOAD)
    }

    override fun finish(id: String) {
        if (current == id) {
            current = null
            queue.close() // 生成结束时播放器仍可能有积压；下次插话仍需 flush。
        }
    }

    override suspend fun interrupt() {
        current = null
        writer?.cancelAndJoin()
        writer = null
        queue.cancel()
        audio.flush()
    }

    companion object { private const val QUEUE_LIMIT = 128 }
}

class DuplexCall(
    private val transport: CallTransport,
    private val createAudio: suspend () -> DuplexAudio,
    private val trace: (String) -> Unit = {},
    private val clock: () -> Long = ::monotonicMs,
    private val executeTool: suspend (CallEvent.ToolCall) -> String = { throw CallFailure(CallIssue.PROTOCOL) },
) {
    suspend fun run(report: (CallPhase) -> Unit) {
        try {
            report(CallPhase.CONNECTING)
            val start = clock()
            withTimeoutOrNull(SETUP_MS) { transport.open() } ?: throw CallFailure(CallIssue.TIMEOUT)
            currentCoroutineContext().ensureActive()
            trace("call=ready setupMs=${clock() - start}")
            createAudio().use { audio -> converse(audio, report) }
        } finally {
            transport.close()
            trace("call=closed")
        }
    }

    private suspend fun converse(audio: DuplexAudio, report: (CallPhase) -> Unit): Unit = coroutineScope {
        val metrics = RealtimeMetricsRecorder(clock, trace)
        val player = ReplyPlayer(this, audio, clock, trace, metrics)
        launch {
            audio.capture.collect { frame -> ensureActive(); transport.send(frame) }
            throw CallFailure(CallIssue.AUDIO)
        }
        Conversation(transport, player, clock, trace, executeTool, metrics) { audio.lastVoiceAt }.run(report)
    }

    private companion object { const val SETUP_MS = 15_000L }
}

/** Media-independent response, interruption and tool ordering. */
internal class Conversation(
    private val transport: CallControl,
    private val player: ReplyPlayback,
    private val clock: () -> Long,
    private val trace: (String) -> Unit,
    private val executeTool: suspend (CallEvent.ToolCall) -> String,
    private val metrics: RealtimeMetricsRecorder = RealtimeMetricsRecorder(clock, trace),
    private val lastVoiceAt: () -> Long? = { null },
) {
    suspend fun run(report: (CallPhase) -> Unit) {
        try {
            converse(report)
        } finally {
            metrics.finish()
            metrics.summary().let { if (it.samples > 0) trace("turns=$it") }
        }
    }

    private suspend fun converse(report: (CallPhase) -> Unit): Unit = coroutineScope {
        val tools = ToolQueue(this, transport, executeTool, trace, metrics)
        val responses = LinkedHashSet<String>()
        var active: String? = null
        var hasTools = false
        var hearing = false
        var endedAt: Long? = null
        report(CallPhase.LISTENING)
        while (isActive) {
            val event = transport.receive()
            ensureActive()
            when (event) {
                CallEvent.SpeechStarted -> {
                    val generating = active != null || tools.busy
                    val heardAt = clock()
                    active = null
                    hasTools = false
                    hearing = true
                    endedAt = null
                    tools.cancel()
                    player.interrupt()
                    if (generating) transport.cancelReply()
                    trace("call=speech cancel=$generating")
                    report(CallPhase.HEARING)
                    tools.join()
                    if (generating) metrics.markBargeStop(clock() - heardAt)
                    metrics.finish()
                }
                CallEvent.SpeechEnded -> {
                    hearing = false
                    endedAt = clock()
                    metrics.start(lastVoiceAt())
                    report(CallPhase.THINKING)
                }
                is CallEvent.Reply -> {
                    if (!responses.add(event.id)) continue
                    if (responses.size > HISTORY) responses.remove(responses.first())
                    if (hearing) continue
                    active = event.id
                    hasTools = false
                    metrics.markReply()
                    player.begin(event.id, endedAt)
                    if (player.streamsAudio) report(CallPhase.REPLYING)
                    endedAt = null
                }
                is CallEvent.ToolCall -> {
                    if (hearing || active != event.responseId) {
                        trace("tool=dropped reason=inactive_response")
                        continue
                    }
                    player.interrupt()
                    report(CallPhase.THINKING)
                    metrics.markTool()
                    tools.submit(event)
                    hasTools = true
                }
                is CallEvent.Audio -> if (event.id == player.current) {
                    player.enqueue(event)
                    report(CallPhase.REPLYING)
                }
                is CallEvent.Done -> if (event.id == active) {
                    active = null
                    player.finish(event.id)
                    if (hasTools) tools.continueResponse() else {
                        metrics.markCompleted()
                        report(CallPhase.LISTENING)
                    }
                }
            }
        }
    }

    private companion object { const val HISTORY = 256 }
}

/** Only the receive loop mutates the queue. Link jobs before dispatch to guarantee FIFO even on multi-threaded IO. */
private class ToolQueue(
    private val scope: CoroutineScope,
    private val transport: CallControl,
    private val execute: suspend (CallEvent.ToolCall) -> String,
    private val trace: (String) -> Unit,
    private val metrics: RealtimeMetricsRecorder,
) {
    private val jobs = mutableListOf<Job>()
    private val seen = LinkedHashSet<String>()
    val busy get() = jobs.any { it.isActive }

    fun submit(event: CallEvent.ToolCall) {
        if (!seen.add(event.callId)) {
            trace("tool=dropped reason=duplicate")
            return
        }
        if (seen.size > MAX_IDS) seen.remove(seen.first())
        enqueue(MAX_PENDING) {
            val output = try {
                execute(event).take(MAX_OUTPUT_CHARS)
            } catch (e: CancellationException) {
                trace("tool=interrupted outcome_may_be_uncertain")
                throw e
            } catch (e: Exception) {
                trace("tool=failed type=${e.javaClass.simpleName}")
                "Tool failed safely; do not repeat automatically."
            }
            currentCoroutineContext().ensureActive()
            transport.sendToolOutput(event.callId, output)
            metrics.markToolResult()
            trace("tool=result_sent")
        }
    }

    fun continueResponse() = enqueue(MAX_PENDING + 1) { transport.requestResponse() }
    fun cancel() = jobs.forEach(Job::cancel)
    suspend fun join() { jobs.joinAll(); jobs.clear() }

    private fun enqueue(limit: Int, action: suspend () -> Unit) {
        jobs.removeAll { it.isCompleted }
        if (jobs.size >= limit) throw CallFailure(CallIssue.OVERLOAD)
        val previous = jobs.lastOrNull()
        jobs += scope.launch {
            previous?.join()
            ensureActive()
            action()
        }
    }
    private companion object {
        const val MAX_PENDING = 4
        const val MAX_IDS = 256
        const val MAX_OUTPUT_CHARS = 8_000
    }
}
