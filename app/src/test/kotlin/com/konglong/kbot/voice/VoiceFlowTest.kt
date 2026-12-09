package com.konglong.kbot.voice

import com.konglong.kbot.core.session.SessionState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VoiceFlowTest {
    private val ready = VoiceSnapshot(micGranted = true, sessionState = SessionState.IDLE)

    @Test
    fun `一切就绪时可以听`() {
        assertTrue(VoiceFlow.shouldListen(ready))
        assertEquals(VoicePhase.READY, VoiceFlow.phase(ready))
    }

    @Test
    fun `这些情况不该开始听`() {
        assertFalse(VoiceFlow.shouldListen(ready.copy(recognitionAvailable = false)))
        assertFalse(VoiceFlow.shouldListen(ready.copy(micGranted = false)))
        assertFalse(VoiceFlow.shouldListen(ready.copy(paused = true)))
        assertFalse(VoiceFlow.shouldListen(ready.copy(foreground = false)))
        assertFalse(VoiceFlow.shouldListen(ready.copy(speaking = true)))
        assertFalse(VoiceFlow.shouldListen(ready.copy(confirming = true)))
        assertFalse(VoiceFlow.shouldListen(ready.copy(turnPending = true)))
        assertFalse(VoiceFlow.shouldListen(ready.copy(sessionState = SessionState.RUNNING)))
        assertFalse(VoiceFlow.shouldListen(ready.copy(sessionState = SessionState.AWAITING_CONFIRMATION)))
        assertFalse(VoiceFlow.shouldListen(ready.copy(sessionState = null)))
    }

    @Test
    fun `完成和失败之后可以接着听`() {
        assertTrue(VoiceFlow.shouldListen(ready.copy(sessionState = SessionState.COMPLETED)))
        assertTrue(VoiceFlow.shouldListen(ready.copy(sessionState = SessionState.FAILED)))
    }

    @Test
    fun `阶段按优先级判定`() {
        val running = ready.copy(sessionState = SessionState.RUNNING)
        assertEquals(VoicePhase.UNAVAILABLE, VoiceFlow.phase(running.copy(recognitionAvailable = false, micGranted = false)))
        assertEquals(VoicePhase.NEED_PERMISSION, VoiceFlow.phase(running.copy(micGranted = false)))
        assertEquals(VoicePhase.CONFIRMING, VoiceFlow.phase(running.copy(confirming = true, speaking = true)))
        assertEquals(VoicePhase.CONFIRMING, VoiceFlow.phase(ready.copy(sessionState = SessionState.AWAITING_CONFIRMATION)))
        assertEquals(VoicePhase.SPEAKING, VoiceFlow.phase(running.copy(speaking = true, working = true)))
        assertEquals(VoicePhase.LISTENING, VoiceFlow.phase(ready.copy(listening = true)))
        assertEquals(VoicePhase.WORKING, VoiceFlow.phase(running.copy(working = true)))
        assertEquals(VoicePhase.THINKING, VoiceFlow.phase(running))
        assertEquals(VoicePhase.THINKING, VoiceFlow.phase(ready.copy(turnPending = true)))
        assertEquals(VoicePhase.PAUSED, VoiceFlow.phase(ready.copy(paused = true)))
        assertEquals(VoicePhase.PAUSED, VoiceFlow.phase(ready.copy(foreground = false)))
    }

    @Test
    fun `点头像：先打断朗读，再点才停止运行`() {
        assertEquals(TapAction.INTERRUPT_SPEECH, VoiceFlow.onTap(VoicePhase.SPEAKING))
        assertEquals(TapAction.STOP_RUN, VoiceFlow.onTap(VoicePhase.WORKING))
        assertEquals(TapAction.STOP_RUN, VoiceFlow.onTap(VoicePhase.THINKING))
        assertEquals(TapAction.PAUSE, VoiceFlow.onTap(VoicePhase.LISTENING))
        assertEquals(TapAction.RESUME, VoiceFlow.onTap(VoicePhase.PAUSED))
        assertEquals(TapAction.REQUEST_PERMISSION, VoiceFlow.onTap(VoicePhase.NEED_PERMISSION))
        assertEquals(TapAction.NONE, VoiceFlow.onTap(VoicePhase.CONFIRMING))
    }
}
