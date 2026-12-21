package com.konglong.kbot.realtime

import android.content.Context
import com.konglong.kbot.core.realtime.CallPcm
import com.konglong.kbot.core.realtime.PlaybackGate
import kotlinx.coroutines.CoroutineScope
import org.webrtc.audio.JavaAudioDeviceModule
import java.io.Closeable

/** Reuse the ADM's mono capture for local interruption. No second AudioRecord or PCM upload. */
internal class RtcSound(context: Context, scope: CoroutineScope, trace: (String) -> Unit, error: () -> Unit) : Closeable {
    private val vad = LocalVad(trace)
    private val frame = ByteArray(CallPcm.INPUT_BYTES)
    private var offset = 0
    private var muted = true
    private var closed = false
    val module: JavaAudioDeviceModule = JavaAudioDeviceModule.builder(context)
        .setInputSampleRate(CallPcm.INPUT_HZ).setUseStereoInput(false)
        .setUseHardwareAcousticEchoCanceler(JavaAudioDeviceModule.isBuiltInAcousticEchoCancelerSupported())
        .setUseHardwareNoiseSuppressor(JavaAudioDeviceModule.isBuiltInNoiseSuppressorSupported())
        .setAudioRecordErrorCallback(object : JavaAudioDeviceModule.AudioRecordErrorCallback {
            override fun onWebRtcAudioRecordInitError(message: String) = error()
            override fun onWebRtcAudioRecordStartError(code: JavaAudioDeviceModule.AudioRecordStartErrorCode, message: String) = error()
            override fun onWebRtcAudioRecordError(message: String) = error()
        })
        .setAudioTrackErrorCallback(object : JavaAudioDeviceModule.AudioTrackErrorCallback {
            override fun onWebRtcAudioTrackInitError(message: String) = error()
            override fun onWebRtcAudioTrackStartError(code: JavaAudioDeviceModule.AudioTrackStartErrorCode, message: String) = error()
            override fun onWebRtcAudioTrackError(message: String) = error()
        })
        .setSamplesReadyCallback { if (it.sampleRate == CallPcm.INPUT_HZ && it.channelCount == 1) samples(it.data) }
        .createAudioDeviceModule()
    private val gate = PlaybackGate(scope, { module.setSpeakerMute(true) }, { module.setSpeakerMute(muted) }, trace)

    private fun samples(bytes: ByteArray) = synchronized(gate) {
        if (closed || muted) return@synchronized
        var cursor = 0
        while (cursor < bytes.size) {
            val n = minOf(bytes.size - cursor, frame.size - offset)
            bytes.copyInto(frame, offset, cursor, cursor + n)
            offset += n; cursor += n
            if (offset == frame.size) {
                gate.observe(vad.speech(frame), true)
                offset = 0
            }
        }
    }
    fun mute(value: Boolean) = synchronized(gate) {
        muted = value
        offset = 0
        gate.reset()
        module.setSpeakerMute(value)
    }
    override fun close() {
        synchronized(gate) { closed = true; gate.reset(); vad.close() }
        module.release()
    }
}
