package com.konglong.kbot.core.realtime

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
}

/** 一通电话独占一个连接。open 返回表示服务端已确认音频格式。 */
interface CallTransport : Closeable {
    suspend fun open()
    suspend fun receive(): CallEvent
    fun send(frame: ByteArray)
    fun cancelReply()
}

interface DuplexAudio : Closeable {
    val capture: Flow<ByteArray>
    /** 可取消，返回时该块已写入系统播放缓冲。 */
    suspend fun play(bytes: ByteArray, onFirstWrite: (() -> Unit)?)
    fun flush()
}

/** 网络收包不等待播放。插话时取消整个旧队列，包括已经被播放器取出的块。 */
private class ReplyPlayer(
    private val scope: CoroutineScope,
    private val audio: DuplexAudio,
    private val clock: () -> Long,
    private val trace: (String) -> Unit,
) {
    private class Chunk(val bytes: ByteArray, val firstWrite: (() -> Unit)?)
    private var endedAt: Long? = null
    private var writer: Job? = null
    private var queue = Channel<Chunk>(QUEUE_LIMIT)
    var current: String? = null
        private set

    suspend fun begin(id: String, speechEnd: Long?) {
        if (writer != null) interrupt()
        current = id
        endedAt = speechEnd
        val chunks = Channel<Chunk>(QUEUE_LIMIT)
        queue = chunks
        writer = scope.launch { for (chunk in chunks) audio.play(chunk.bytes, chunk.firstWrite) }
    }

    fun enqueue(chunk: CallEvent.Audio) {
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

    fun finish(id: String) {
        if (current == id) {
            current = null
            queue.close() // 生成结束时播放器仍可能有积压；下次插话仍需 flush。
        }
    }

    suspend fun interrupt() {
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
    private val createAudio: () -> DuplexAudio,
    private val trace: (String) -> Unit = {},
    private val clock: () -> Long = ::monotonicMs,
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
        report(CallPhase.LISTENING)
        var hearing = false
        var endedAt: Long? = null
        while (isActive) {
            val event = transport.receive()
            ensureActive()
            when (event) {
                CallEvent.SpeechStarted -> {
                    endedAt = null
                    hearing = true
                    val generating = player.current != null
                    player.interrupt()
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
                    player.begin(event.id, endedAt)
                    endedAt = null
                }
                is CallEvent.Audio -> if (event.id == player.current) {
                    player.enqueue(event)
                    report(CallPhase.REPLYING)
                }
                is CallEvent.Done -> if (event.id == player.current) {
                    player.finish(event.id)
                    report(CallPhase.LISTENING)
                }
            }
        }
    }

    private companion object { const val SETUP_MS = 15_000L }
}
