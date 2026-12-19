package com.konglong.kbot.core.realtime

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import java.io.Closeable
import java.io.IOException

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
    suspend fun play(bytes: ByteArray)
    fun flush()
}

/** 网络收包不等待播放。插话时取消整个旧队列，包括已经被播放器取出的块。 */
private class ReplyPlayer(private val scope: CoroutineScope, private val audio: DuplexAudio) {
    private var writer: Job? = null
    private var queue = Channel<ByteArray>(QUEUE_LIMIT)
    var current: String? = null
        private set

    suspend fun begin(id: String) {
        if (writer != null) interrupt()
        current = id
        queue = Channel(QUEUE_LIMIT)
        writer = scope.launch { for (chunk in queue) audio.play(chunk) }
    }

    fun enqueue(chunk: CallEvent.Audio) {
        if (current == chunk.id && queue.trySend(chunk.bytes).isFailure) throw CallFailure(CallIssue.OVERLOAD)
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
) {
    suspend fun run(report: (CallPhase) -> Unit) {
        try {
            report(CallPhase.CONNECTING)
            withTimeoutOrNull(SETUP_MS) { transport.open() } ?: throw CallFailure(CallIssue.TIMEOUT)
            currentCoroutineContext().ensureActive()
            trace("call=ready")
            createAudio().use { audio -> converse(audio, report) }
        } finally {
            transport.close()
            trace("call=closed")
        }
    }

    private suspend fun converse(audio: DuplexAudio, report: (CallPhase) -> Unit): Unit = coroutineScope {
        val player = ReplyPlayer(this, audio)
        launch {
            audio.capture.collect { frame -> ensureActive(); transport.send(frame) }
            throw CallFailure(CallIssue.AUDIO)
        }
        report(CallPhase.LISTENING)
        var hearing = false
        var endedAt = 0L
        while (isActive) {
            val event = transport.receive()
            ensureActive()
            when (event) {
                CallEvent.SpeechStarted -> {
                    hearing = true
                    val generating = player.current != null
                    player.interrupt()
                    if (generating) transport.cancelReply()
                    trace("call=speech cancel=$generating")
                    report(CallPhase.HEARING)
                }
                CallEvent.SpeechEnded -> {
                    hearing = false
                    endedAt = System.nanoTime()
                    report(CallPhase.THINKING)
                }
                is CallEvent.Reply -> if (!hearing) player.begin(event.id)
                is CallEvent.Audio -> if (event.id == player.current) {
                    if (endedAt != 0L) {
                        trace("call=first_audio afterSpeechEventMs=" + (System.nanoTime() - endedAt) / 1_000_000)
                        endedAt = 0L
                    }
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
