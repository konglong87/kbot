package com.konglong.kbot.voice

import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.core.session.isActive

/** 全屏语音模式此刻处在哪个阶段，界面据此显示头像状态和文字。 */
enum class VoicePhase { UNAVAILABLE, NEED_PERMISSION, CONFIRMING, SPEAKING, LISTENING, WORKING, THINKING, PAUSED, READY }

/** 决定阶段所需的全部输入。 */
data class VoiceSnapshot(
    val recognitionAvailable: Boolean = true,
    val micGranted: Boolean = false,
    /** 用户主动暂停了免提。 */
    val paused: Boolean = false,
    /** 页面在前台。 */
    val foreground: Boolean = true,
    val listening: Boolean = false,
    /** 还有话没念完（含排队中）。 */
    val speaking: Boolean = false,
    val sessionState: SessionState? = null,
    /** 刚发出一句话，session 状态还没来得及变成运行中。 */
    val turnPending: Boolean = false,
    /** 有待用户回答的确认（等的是确认请求，不是状态）。 */
    val confirming: Boolean = false,
    /** bot 正在一步步操作手机。 */
    val working: Boolean = false,
) {
    val sessionActive: Boolean get() = sessionState?.isActive == true
}

enum class TapAction { INTERRUPT_SPEECH, PAUSE, RESUME, STOP_RUN, REQUEST_PERMISSION, NONE }

object VoiceFlow {
    fun phase(s: VoiceSnapshot): VoicePhase = when {
        !s.recognitionAvailable -> VoicePhase.UNAVAILABLE
        !s.micGranted -> VoicePhase.NEED_PERMISSION
        s.confirming || s.sessionState == SessionState.AWAITING_CONFIRMATION -> VoicePhase.CONFIRMING
        s.speaking -> VoicePhase.SPEAKING
        s.listening -> VoicePhase.LISTENING
        s.sessionActive || s.turnPending -> if (s.working) VoicePhase.WORKING else VoicePhase.THINKING
        s.paused || !s.foreground -> VoicePhase.PAUSED
        else -> VoicePhase.READY
    }

    /** 是否可以开始听下一句：bot 没在跑、没在念、没有待确认，用户也没暂停。 */
    fun shouldListen(s: VoiceSnapshot): Boolean =
        s.recognitionAvailable && s.micGranted && s.foreground && !s.paused &&
            s.sessionState != null && !s.sessionActive && !s.turnPending && !s.confirming && !s.speaking

    /** 点一下大头像：先打断朗读，再点才停止运行。 */
    fun onTap(phase: VoicePhase): TapAction = when (phase) {
        VoicePhase.SPEAKING -> TapAction.INTERRUPT_SPEECH
        VoicePhase.LISTENING -> TapAction.PAUSE
        VoicePhase.PAUSED, VoicePhase.READY -> TapAction.RESUME
        VoicePhase.WORKING, VoicePhase.THINKING -> TapAction.STOP_RUN
        VoicePhase.NEED_PERMISSION -> TapAction.REQUEST_PERMISSION
        VoicePhase.CONFIRMING, VoicePhase.UNAVAILABLE -> TapAction.NONE
    }
}
