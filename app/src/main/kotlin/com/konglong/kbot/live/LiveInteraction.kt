package com.konglong.kbot.live

import com.konglong.kbot.core.live.*
import com.konglong.kbot.voice.ListenState
import com.konglong.kbot.voice.VoiceEngine
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** 两个入口共用同一轮对话策略。识别回调只更新字幕，只有最终一句进入路由。 */
class LiveInteraction(
    private val scope: CoroutineScope,
    target: LiveTarget,
    private val voice: VoiceEngine,
    private val clock: () -> Long,
    private val trace: (String) -> Unit,
) {
    private val session: RealtimeSession = LocalRealtimeSession(LiveCoordinator(scope, target, clock, trace))
    val state = session.state
    private val recording = MutableStateFlow(false)
    val listening = recording.asStateFlow()
    private val notice = MutableStateFlow<String?>(null)
    val message = combine(state, recording, voice.listenState, notice) { current, active, input, hint ->
        if (active) (input as? ListenState.Partial)?.text?.take(MAX_CAPTION) ?: "我在听，说一句话…"
        else hint ?: current.reply
    }
    private var audio: Job? = null

    fun send(intent: LiveIntent) {
        silence()
        notice.value = null
        if (intent == LiveIntent.Stop) session.interrupt() else session.submit(session.beginInput(), intent)
    }

    fun toggleMic() {
        if (recording.value) return silence()
        // 进入语音输入前先取消待执行动作，不让用户一边改口一边被点击。
        if (state.value.busy) return send(LiveIntent.Stop)
        silence()
        if (!voice.recognitionAvailable()) {
            notice.value = "系统识别不可用，请用按钮或文字。"
            return
        }
        val ticket = session.beginInput()
        audio = scope.launch {
            trace("mic=start")
            recording.value = true
            val startedAt = clock()
            try {
                val heard = withTimeoutOrNull(LISTEN_MS) { voice.listenOnce() }
                ensureActive()
                recording.value = false
                if (clock() - startedAt >= LISTEN_MS) {
                    notice.value = "听取超时，请再试一次。"
                    return@launch
                }
                if (heard.isNullOrBlank()) {
                    trace("mic=empty")
                    notice.value = if (voice.listenState.value is ListenState.Error) "识别暂不可用，请重试或用按钮。" else "没有听清，请再说一次。"
                    return@launch
                }
                trace("mic=final elapsedMs=${clock() - startedAt}")
                notice.value = null
                if (!session.submit(ticket, TurnRouter.route(heard))) return@launch
                val result = state.first { !it.busy }
                if (result.phase != LivePhase.STOPPED) voice.speak(result.reply)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                trace("audio=fault type=${e.javaClass.simpleName}")
                notice.value = "语音服务出错，请用按钮。"
            } finally {
                if (currentCoroutineContext().isActive) recording.value = false
            }
        }
    }

    private fun silence() {
        audio?.cancel()
        audio = null
        recording.value = false
        voice.stopSpeaking()
    }

    fun pause() {
        send(LiveIntent.Stop)
        voice.release()
    }

    fun close() {
        silence()
        session.close()
        voice.release()
        trace("session=closed")
    }

    private companion object {
        const val LISTEN_MS = 15_000L
        const val MAX_CAPTION = 32
    }
}
