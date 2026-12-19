package com.konglong.kbot.realtime

import android.annotation.SuppressLint
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import com.konglong.kbot.core.realtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow

/** 仅在会话就绪后构建，非阻塞读写让挂断不依赖下一次硬件回调。 */
class AndroidDuplexAudio private constructor(
    private val input: AudioRecord,
    private val output: AudioTrack,
    private val aec: AcousticEchoCanceler?,
) : DuplexAudio {
    override val capture = flow {
        input.startRecording()
        if (input.recordingState != AudioRecord.RECORDSTATE_RECORDING) fail()
        while (currentCoroutineContext().isActive) {
            val frame = ByteArray(CallPcm.INPUT_BYTES)
            var offset = 0
            while (offset < frame.size) {
                currentCoroutineContext().ensureActive()
                val n = input.read(frame, offset, frame.size - offset, AudioRecord.READ_NON_BLOCKING)
                if (n < 0) fail()
                if (n == 0) delay(POLL_MS)
                offset += n
            }
            emit(frame)
        }
    }

    override suspend fun play(bytes: ByteArray) {
        if (output.playState != AudioTrack.PLAYSTATE_PLAYING) output.play()
        var offset = 0
        while (offset < bytes.size) {
            currentCoroutineContext().ensureActive()
            val n = output.write(bytes, offset, bytes.size - offset, AudioTrack.WRITE_NON_BLOCKING)
            if (n < 0) fail()
            if (n == 0) delay(POLL_MS)
            offset += n
        }
    }

    override fun flush() {
        if (output.playState == AudioTrack.PLAYSTATE_PLAYING) output.pause()
        output.flush()
    }

    override fun close() {
        runCatching { flush() }
        runCatching { input.stop() }
        runCatching { aec?.release() }
        try { input.release() } finally { output.release() }
    }

    companion object {
        private const val POLL_MS = 5L
        private const val FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private const val IN = AudioFormat.CHANNEL_IN_MONO
        private const val OUT = AudioFormat.CHANNEL_OUT_MONO
        private fun fail(): Nothing = throw CallFailure(CallIssue.AUDIO)

        @SuppressLint("MissingPermission")
        fun open(): AndroidDuplexAudio {
            val minIn = AudioRecord.getMinBufferSize(CallPcm.INPUT_HZ, IN, FORMAT)
            val minOut = AudioTrack.getMinBufferSize(CallPcm.OUTPUT_HZ, OUT, FORMAT)
            if (minIn <= 0 || minOut <= 0) fail()
            val input = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, CallPcm.INPUT_HZ,
                IN, FORMAT, maxOf(minIn, CallPcm.INPUT_BYTES * 5))
            var track: AudioTrack? = null
            try {
                if (input.state != AudioRecord.STATE_INITIALIZED) fail()
                track = AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(FORMAT).setChannelMask(OUT)
                        .setSampleRate(CallPcm.OUTPUT_HZ).build())
                    .setBufferSizeInBytes(minOut).setTransferMode(AudioTrack.MODE_STREAM).build()
                if (track.state != AudioTrack.STATE_INITIALIZED) fail()
                val aec = runCatching { AcousticEchoCanceler.create(input.audioSessionId) }.getOrNull()
                runCatching { aec?.enabled = true }
                return AndroidDuplexAudio(input, track, aec)
            } catch (e: Throwable) {
                input.release()
                track?.release()
                throw e
            }
        }
    }
}
