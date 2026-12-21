package com.konglong.kbot.core.realtime

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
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
    val capture: Flow<ByteArray>
    /** 可取消，返回时该块已写入系统播放缓冲。 */
    suspend fun play(bytes: ByteArray, onFirstWrite: (() -> Unit)?)
    fun flush()
}

internal interface ReplyPlayback {
    val current: String?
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
) : ReplyPlayback {
    private class Chunk(val bytes: ByteArray, val firstWrite: (() -> Unit)?)
    private var endedAt: Long? = null
    private var writer: Job? = null
    private var queue = Channel<Chunk>(QUEUE_LIMIT)
    override var current: String? = null
        private set

    override suspend fun begin(id: String, speechEnd: Long?) {
        if (writer != null) interrupt()
        current = id
        endedAt = speechEnd
        val chunks = Channel<Chunk>(QUEUE_LIMIT)
        queue = chunks
        writer = scope.launch { for (chunk in chunks) audio.play(chunk.bytes, chunk.firstWrite) }
    }

    override fun enqueue(chunk: CallEvent.Audio) {
        if (current != chunk.id) return
        val firstWrite = endedAt?.let { end ->
            endedAt = null
            val received = clock()
            trace("call=first_audio afterSpeechEventMs=${received - end}")
            val callback: () -> Unit = {
                val written = clock()
                trace("call=first_write afterSpeechEventMs=${written - end} queueMs=${written - received}")
            }
            callback
        }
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
        val player = ReplyPlayer(this, audio, clock, trace)
        launch {
            audio.capture.collect { frame -> ensureActive(); transport.send(frame) }
            throw CallFailure(CallIssue.AUDIO)
        }
        Conversation(transport, player, clock, trace, executeTool).run(report)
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
) {
    suspend fun run(report: (CallPhase) -> Unit): Unit = coroutineScope {
        val toolJobs = ConcurrentHashMap.newKeySet<Job>()
        val toolSerial = Mutex()
        data class ToolBatch(var pending: Int = 0, var serverDone: Boolean = false)
        val toolBatches = HashMap<String, ToolBatch>()
        val seenToolCalls = LinkedHashSet<String>()
        report(CallPhase.LISTENING)
        var activeResponse: String? = null
        var hearing = false
        var endedAt: Long? = null
        while (isActive) {
            val event = transport.receive()
            ensureActive()
            when (event) {
                CallEvent.SpeechStarted -> {
                    val activeTools = toolJobs.filter { it.isActive }
                    val generating = player.current != null || activeTools.isNotEmpty()
                    activeResponse = null
                    synchronized(toolBatches) { toolBatches.clear() }
                    activeTools.forEach(Job::cancel)
                    player.interrupt()
                    activeTools.joinAll()
                    endedAt = null
                    hearing = true
                    if (generating) transport.cancelReply()
                    trace("call=speech cancel=$generating")
                    report(CallPhase.HEARING)
                }
                CallEvent.SpeechEnded -> {
                    hearing = false
                    endedAt = clock()
                    report(CallPhase.THINKING)
                }
                is CallEvent.Reply -> if (!hearing) {
                    activeResponse = event.id
                    player.begin(event.id, endedAt)
                    if (player !is ReplyPlayer) report(CallPhase.REPLYING)
                    endedAt = null
                }
                is CallEvent.ToolCall -> {
                    if (hearing || activeResponse != event.responseId) {
                        trace("tool=dropped reason=inactive_response")
                        continue
                    }
                    player.interrupt()
                    if (toolJobs.count { it.isActive } >= MAX_PENDING_TOOLS) throw CallFailure(CallIssue.OVERLOAD)
                    val duplicate = !seenToolCalls.add(event.callId)
                    while (seenToolCalls.size > MAX_TOOL_IDS) seenToolCalls.remove(seenToolCalls.first())
                    synchronized(toolBatches) {
                        toolBatches.getOrPut(event.responseId) { ToolBatch() }.pending++
                    }
                    val tool = launch {
                        try {
                            toolSerial.withLock {
                                if (duplicate) {
                                    trace("tool=duplicate")
                                    transport.sendToolOutput(event.callId, "Duplicate call id; action was not repeated.")
                                } else {
                                    try {
                                        val output = executeTool(event).take(MAX_TOOL_OUTPUT_CHARS)
                                        ensureActive()
                                        transport.sendToolOutput(event.callId, output)
                                        trace("tool=result_sent name=${event.name}")
                                    } catch (e: CancellationException) {
                                        trace("tool=interrupted name=${event.name}; outcome_may_be_uncertain")
                                        throw e
                                    } catch (e: Exception) {
                                        trace("tool=failed name=${event.name} type=${e.javaClass.simpleName}")
                                        transport.sendToolOutput(event.callId, "Tool failed safely; do not repeat automatically.")
                                    }
                                }
                            }
                        } finally {
                            synchronized(toolBatches) { toolBatches[event.responseId]?.let { pendingBatch ->
                                pendingBatch.pending--
                                if (pendingBatch.serverDone && pendingBatch.pending == 0) {
                                    toolBatches.remove(event.responseId)
                                    transport.requestResponse()
                                }
                            } }
                        }
                    }
                    toolJobs.add(tool)
                    tool.invokeOnCompletion { toolJobs.remove(tool) }
                }
                is CallEvent.Audio -> if (event.id == player.current) {
                    player.enqueue(event)
                    report(CallPhase.REPLYING)
                }
                is CallEvent.Done -> {
                    if (event.id == player.current) {
                        player.finish(event.id)
                        report(CallPhase.LISTENING)
                    }
                    if (event.id == activeResponse) activeResponse = null
                    synchronized(toolBatches) { toolBatches[event.id]?.let { batch ->
                        batch.serverDone = true
                        if (batch.pending == 0) {
                            toolBatches.remove(event.id)
                            transport.requestResponse()
                        }
                    } }
                }
            }
        }
    }

    private companion object { const val MAX_TOOL_OUTPUT_CHARS = 8_000; const val MAX_TOOL_IDS = 256; const val MAX_PENDING_TOOLS = 4 }
}
