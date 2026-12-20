package com.konglong.kbot.live

import com.konglong.kbot.core.live.*
import com.konglong.kbot.voice.ListenState
import com.konglong.kbot.voice.LocalSpeech
import com.konglong.kbot.voice.VoiceEngine
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** 两个入口共用同一轮对话策略。识别回调只更新字幕，只有最终一句进入路由。 */
class LiveInteraction(
    private val scope: CoroutineScope,
    target: LiveTarget,
    private val voice: VoiceEngine,
    private val clock: () -> Long,
    private var mode: VoiceMode = VoiceMode.SYSTEM,
    screen: ScreenContextEngine? = null,
    private val trace: (String) -> Unit,
) {
    private val session: RealtimeSession = LocalRealtimeSession(LiveCoordinator(scope, target, clock, trace, screen))
    val state = session.state
    private val recording = MutableStateFlow(false)
    private val barge = BargeIn(clock, trace)
    val listening = recording.asStateFlow()
    val capturing = combine(recording, barge.active) { single, duringReply -> single || duringReply }
    private val notice = MutableStateFlow<String?>(null)
    val message = combine(state, recording, voice.listenState, notice, barge.active) { current, active, input, hint, interruptible ->
        if (active || interruptible) (input as? ListenState.Partial)?.text?.take(MAX_CAPTION)
            ?: if (interruptible) "可插话 · ${current.reply}" else "我在听，说一句话…"
        else hint ?: current.reply
    }
    private var audio: Job? = null

    fun selectMode(next: VoiceMode) {
        if (mode == next) return
        silence()
        notice.value = null
        mode = next
        trace("mic=mode value=$mode")
    }

    fun send(intent: LiveIntent) {
        silence()
        notice.value = null
        if (intent == LiveIntent.Stop) session.interrupt() else session.submit(session.beginInput(), intent)
    }

    fun toggleMic() {
        if (recording.value || barge.active.value) return silence()
        // 进入语音输入前先取消待执行动作，不让用户一边改口一边被点击。
        if (state.value.busy) return send(LiveIntent.Stop)
        silence()
        val local = (voice as? LocalSpeech)?.takeIf { mode != VoiceMode.SYSTEM }
        if (mode != VoiceMode.SYSTEM && local?.onDeviceAvailable() != true) {
            notice.value = "本机识别不可用，请检查中文语音包或使用文字。"
            return
        }
        if (local == null && !voice.recognitionAvailable()) {
            notice.value = "系统识别不可用，请用按钮或文字。"
            return
        }
        val ticket = session.beginInput()
        audio = scope.launch {
            trace("mic=start mode=$mode")
            recording.value = true
            val startedAt = clock()
            try {
                val heard = withTimeoutOrNull(LISTEN_MS) {
                    if (local == null) voice.listenOnce() else {
                        var began = false
                        local.listenLocal {
                            if (!began) trace("mic=speech elapsedMs=${clock() - startedAt}")
                            began = true
                        }
                    }
                }
                ensureActive()
                recording.value = false
                if (clock() - startedAt >= LISTEN_MS) {
                    notice.value = "听取超时，请再试一次。"
                    return@launch
                }
                if (heard.isNullOrBlank()) {
                    trace("mic=empty")
                    notice.value = when {
                        voice.listenState.value !is ListenState.Error -> "没有听清，请再说一次。"
                        local != null -> "本机识别失败，请检查中文语音包。未转到联网识别。"
                        else -> "识别暂不可用，请重试或用按钮。"
                    }
                    return@launch
                }
                trace("mic=final elapsedMs=${clock() - startedAt}")
                notice.value = null
                if (!session.submit(ticket, TurnRouter.route(heard))) return@launch
                val result = state.first { !it.busy }
                if (result.phase == LivePhase.STOPPED) return@launch
                if (mode != VoiceMode.HEADSET || local == null) voice.speak(result.reply)
                else respondToInterruption(barge.speak(local, result.reply))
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

    private suspend fun respondToInterruption(text: String?) {
        currentCoroutineContext().ensureActive()
        if (text.isNullOrBlank()) return
        // 同时播放和收音不能确定声源，自动接听的这一句没有写权限。
        when (val intent = TurnRouter.route(text)) {
            LiveIntent.Stop -> session.interrupt()
            LiveIntent.Guide, LiveIntent.Status -> session.submit(session.beginInput(), intent)
            is LiveIntent.Set -> notice.value = "已停播。要改开关，请点麦克风再说一次。"
            LiveIntent.Unknown -> notice.value = "已停播。点麦克风继续说。"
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
