package com.konglong.kbot.live

import com.konglong.kbot.core.live.*
import com.konglong.kbot.core.screen.Bounds
import com.konglong.kbot.voice.ListenState
import com.konglong.kbot.voice.VoiceEngine
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class LiveInteractionTest {
    private val recognised = CompletableDeferred<String?>()
    private val spoken = mutableListOf<String>()
    private var writes = 0
    private val voice = object : VoiceEngine {
        override val listenState = MutableStateFlow<ListenState>(ListenState.Idle)
        override val speaking = MutableStateFlow(false)
        override suspend fun listenOnce(): String? = withContext(NonCancellable) { recognised.await() }
        override suspend fun speak(text: String) { spoken += text }
        override fun stopSpeaking() = Unit
        override fun recognitionAvailable() = true
        override fun release() = Unit
    }
    private val target = object : LiveTarget {
        override suspend fun locate() = SwitchAnchor(Bounds(0, 0, 2, 2), "dark", writes % 2 == 1)
        override suspend fun change(anchor: SwitchAnchor, beforeDispatch: () -> Unit): Boolean {
            beforeDispatch()
            writes++
            return true
        }
    }
    private fun TestScope.turn() = LiveInteraction(this, target, voice, { testScheduler.currentTime }) {}

    @Test fun partialIsCaptionOnlyAndFinalCorrectionWins() = runTest {
        val live = turn()
        live.toggleMic()
        runCurrent()
        voice.listenState.value = ListenState.Partial("打开深色主题")
        assertEquals("打开深色主题", live.message.first())
        advanceTimeBy(LiveCoordinator.GRACE_MS + 1)
        recognised.complete("打开深色主题，不，别开")
        advanceUntilIdle()
        assertEquals(0, writes)
        assertEquals(LivePhase.STOPPED, live.state.value.phase)
        assertTrue(spoken.isEmpty())
    }

    @Test fun lateFinalAfterCloseCannotClickOrSpeak() = runTest {
        val live = turn()
        live.toggleMic()
        runCurrent()
        live.close()
        recognised.complete("开启深色主题")
        advanceUntilIdle()
        assertFalse(live.listening.value)
        assertEquals(0, writes)
        assertTrue(spoken.isEmpty())
    }

    @Test fun spokenFollowupWaitsForVerification() = runTest {
        val live = turn()
        live.send(LiveIntent.Guide)
        runCurrent()
        live.toggleMic()
        recognised.complete("那帮我开一下")
        runCurrent()
        assertEquals(LivePhase.PENDING, live.state.value.phase)
        assertTrue(spoken.isEmpty())
        advanceUntilIdle()
        assertEquals(1, writes)
        assertEquals(LivePhase.DONE, live.state.value.phase)
        assertEquals(listOf(live.state.value.reply), spoken)
    }

    @Test fun microphoneDuringGraceStopsPendingAction() = runTest {
        val live = turn()
        live.send(LiveIntent.Set(true, false))
        runCurrent()
        live.toggleMic()
        advanceUntilIdle()
        assertEquals(0, writes)
        assertEquals(LivePhase.STOPPED, live.state.value.phase)
    }
}
