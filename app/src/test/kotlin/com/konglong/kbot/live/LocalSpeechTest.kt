package com.konglong.kbot.live

import com.konglong.kbot.core.live.*
import com.konglong.kbot.core.screen.Bounds
import com.konglong.kbot.voice.ListenState
import com.konglong.kbot.voice.LocalSpeech
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class LocalSpeechTest {
    private var available = true
    private var startupMs = 0L
    private var canPlay = true
    private var wired = true
    private var networkAttempts = 0
    private var localAttempts = 0
    private var clicks = 0
    private var stopped = false
    private var micClosed = false
    private val final = CompletableDeferred<String>()
    private var begin: (() -> Unit)? = null
    private val voice = object : LocalSpeech {
        override val listenState = MutableStateFlow<ListenState>(ListenState.Idle)
        override val speaking = MutableStateFlow(false)
        override fun recognitionAvailable() = true
        override fun onDeviceAvailable() = available
        override fun wiredOutput() = wired
        override suspend fun listenOnce(): String? { networkAttempts++; return null }
        override suspend fun listenLocal(onSpeech: () -> Unit): String? {
            if (++localAttempts == 1) return "深色主题在哪"
            begin = onSpeech
            return try { final.await() } finally { micClosed = true }
        }
        override suspend fun speak(text: String) {
            delay(startupMs)
            if (!canPlay) return
            speaking.value = true
            try { delay(1500) } finally { speaking.value = false }
        }
        override fun stopSpeaking() { if (speaking.value) stopped = true }
        override fun release() = Unit
    }
    private val target = object : LiveTarget {
        override suspend fun locate() = SwitchAnchor(Bounds(1, 1, 4, 4), "test", false)
        override suspend fun change(anchor: SwitchAnchor, beforeDispatch: () -> Unit): Boolean {
            beforeDispatch()
            clicks++
            return true
        }
    }
    private fun TestScope.start(mode: VoiceMode = VoiceMode.HEADSET): LiveInteraction {
        val turn = LiveInteraction(this, target, voice, { currentTime }, mode) {}
        turn.toggleMic()
        runCurrent()
        return turn
    }

    @Test fun speechStopsPlaybackBeforeFinalAndCannotWrite() = runTest {
        val turn = start()
        assertTrue(voice.speaking.value)
        assertTrue(turn.capturing.first())
        begin!!.invoke()
        runCurrent()
        assertTrue(stopped)
        assertFalse(voice.speaking.value)
        assertFalse(final.isCompleted)
        final.complete("帮我打开")
        advanceUntilIdle()
        assertEquals(0, clicks)
        assertTrue("再说一次" in turn.message.first())
        assertFalse(turn.capturing.first())
    }

    @Test fun disconnectClosesRecognitionWithoutCancellingPlayback() = runTest {
        val turn = start()
        wired = false
        advanceTimeBy(110)
        assertTrue(micClosed)
        assertFalse(turn.capturing.first())
        assertTrue(voice.speaking.value)
        advanceUntilIdle()
        assertFalse(stopped)
    }

    @Test fun noSpeechClosesMicWithPlayback() = runTest {
        val turn = start()
        advanceTimeBy(1600)
        assertTrue(micClosed)
        assertFalse(turn.capturing.first())
        assertEquals(2, localAttempts)
    }

    @Test fun unavailableNeverFallsBackOnline() = runTest {
        available = false
        val turn = start()
        assertEquals(0, localAttempts)
        assertEquals(0, networkAttempts)
        assertTrue("本机识别不可用" in turn.message.first())
    }

    @Test fun speakerNeverOpensFollowup() = runTest {
        wired = false
        start()
        advanceUntilIdle()
        assertEquals(1, localAttempts)
        assertFalse(stopped)
    }

    @Test fun micWaitsForPlaybackAndRechecksHeadset() = runTest {
        startupMs = 800
        val turn = start()
        advanceTimeBy(600)
        assertEquals(1, localAttempts)
        assertFalse(turn.capturing.first())
        wired = false
        advanceUntilIdle()
        assertEquals(1, localAttempts)
    }

    @Test fun failedPlaybackNeverReopensMic() = runTest {
        canPlay = false
        val turn = start()
        advanceUntilIdle()
        assertEquals(1, localAttempts)
        assertFalse(turn.capturing.first())
    }

    @Test fun changingModeDuringStartupCancelsOldReply() = runTest {
        startupMs = 700
        val turn = start()
        turn.selectMode(VoiceMode.SYSTEM)
        advanceUntilIdle()
        assertEquals(1, localAttempts)
        assertEquals(0, networkAttempts)
        assertFalse(turn.capturing.first())
    }

    @Test fun timeoutAfterInterruptionClosesMic() = runTest {
        val turn = start()
        begin!!.invoke()
        advanceTimeBy(8100)
        assertTrue(micClosed)
        assertFalse(turn.capturing.first())
        assertEquals(0, clicks)
    }

    @Test fun leavingPageDropsFollowup() = runTest {
        val turn = start()
        begin!!.invoke()
        turn.pause()
        final.complete("深色主题在哪")
        advanceUntilIdle()
        assertTrue(micClosed)
        assertEquals(LivePhase.STOPPED, turn.state.value.phase)
    }
}
