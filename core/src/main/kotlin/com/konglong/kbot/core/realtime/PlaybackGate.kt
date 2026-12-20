package com.konglong.kbot.core.realtime

import kotlinx.coroutines.*

/** Local false-alarm guard. Confirmed server interruption resets this gate and flushes playback. */
class PlaybackGate(
    private val scope: CoroutineScope,
    private val pause: () -> Unit,
    private val resume: () -> Unit,
    private val trace: (String) -> Unit,
    private val clock: () -> Long = ::monotonicMs,
) {
    private var firstVoicedAt = 0L
    private var voiced = 0
    private var quiet = 0
    private var armed = true
    private var hold = false
    private var expiry: Job? = null

    @get:Synchronized
    val paused: Boolean get() = hold

    /** 60 ms of speech pauses locally; only sustained silence can time out a false alarm. */
    @Synchronized
    fun observe(speech: Boolean, playing: Boolean) {
        if (hold) {
            if (speech) {
                quiet = 0
                expiry?.cancel()
                expiry = null
            } else if (++quiet >= RESET_FRAMES && expiry == null) {
                scheduleResume()
            }
            return
        }
        if (!speech) {
            voiced = 0
            if (!armed && ++quiet >= RESET_FRAMES) armed = true
            return
        }
        quiet = 0
        if (!playing || !armed) {
            voiced = 0
            return
        }
        if (voiced == 0) firstVoicedAt = clock()
        if (++voiced < TRIGGER_FRAMES) return
        voiced = 0
        armed = false
        hold = true
        pause()
        trace("barge=local_pause afterVadMs=${clock() - firstVoicedAt}")
    }

    private fun scheduleResume() {
        expiry = scope.launch {
            delay(CONFIRM_MS)
            synchronized(this@PlaybackGate) {
                if (expiry === coroutineContext.job && isActive && hold && quiet >= RESET_FRAMES) {
                    expiry = null
                    hold = false
                    armed = true
                    resume()
                    trace("barge=resume reason=unconfirmed")
                }
            }
        }
    }

    /** Cloud-confirmed speech, hangup, and playback teardown invalidate any pending resume. */
    @Synchronized
    fun reset() {
        if (hold) trace("barge=discard")
        expiry?.cancel()
        expiry = null
        hold = false
        voiced = 0
        quiet = 0
        armed = true
    }

    private companion object {
        const val TRIGGER_FRAMES = 60 / CallPcm.FRAME_MS
        const val RESET_FRAMES = 200 / CallPcm.FRAME_MS
        const val CONFIRM_MS = 600L
    }
}
