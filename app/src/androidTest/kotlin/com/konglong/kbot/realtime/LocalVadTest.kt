package com.konglong.kbot.realtime

import com.konglong.kbot.core.realtime.CallPcm
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

class LocalVadTest {
    @Test fun silenceDoesNotTrigger() {
        LocalVad { fail(it) }.use { vad ->
            repeat(TEST_FRAMES) { assertFalse(vad.speech(ByteArray(CallPcm.INPUT_BYTES))) }
        }
    }

    @Test fun voicedSignalTriggers() {
        var positives = 0
        LocalVad { fail(it) }.use { vad ->
            repeat(TEST_FRAMES) { frame ->
                if (vad.speech(voicedFrame(frame))) positives++
            }
        }
        assertTrue("Expected formant-like voice signal, positives=$positives", positives >= MIN_VOICE_FRAMES)
    }

    /** Deterministic voice-like harmonics and formants; contains no recorded or vendor voice sample. */
    private fun voicedFrame(frame: Int): ByteArray = ByteArray(CallPcm.INPUT_BYTES).also { bytes ->
        val base = frame * SAMPLES_PER_FRAME
        for (i in 0 until SAMPLES_PER_FRAME) {
            val t = (base + i).toDouble() / CallPcm.INPUT_HZ
            var sample = 0.0
            for (harmonic in 1..MAX_HARMONIC) {
                val hz = FUNDAMENTAL_HZ * harmonic
                val formant = FORMANTS.sumOf { (center, width, gain) ->
                    gain * exp(-0.5 * ((hz - center) / width) * ((hz - center) / width))
                }
                sample += formant * sin(2.0 * PI * hz * t)
            }
            val syllable = 0.35 + 0.65 * (0.5 + 0.5 * sin(2 * PI * SYLLABLE_HZ * t))
            val pcm = (sample * AMPLITUDE * syllable).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort().toInt()
            bytes[i * 2] = pcm.toByte()
            bytes[i * 2 + 1] = (pcm shr 8).toByte()
        }
    }

    private companion object {
        const val TEST_FRAMES = 188
        const val SAMPLES_PER_FRAME = CallPcm.INPUT_HZ * CallPcm.FRAME_MS / 1000
        const val FUNDAMENTAL_HZ = 125
        const val MAX_HARMONIC = 28
        const val AMPLITUDE = 5_000.0
        const val SYLLABLE_HZ = 3.0
        const val MIN_VOICE_FRAMES = 3
        val FORMANTS = listOf(Triple(700.0, 250.0, 1.0), Triple(1_400.0, 400.0, 0.75), Triple(2_500.0, 600.0, 0.4))
    }
}
