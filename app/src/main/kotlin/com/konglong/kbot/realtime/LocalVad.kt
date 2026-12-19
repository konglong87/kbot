package com.konglong.kbot.realtime

import com.konovalov.vad.webrtc.VadWebRTC
import com.konovalov.vad.webrtc.config.FrameSize
import com.konovalov.vad.webrtc.config.Mode
import com.konovalov.vad.webrtc.config.SampleRate
import com.konglong.kbot.core.realtime.CallPcm
import java.io.Closeable

/** 复用上行 PCM，不增开录音器。缺少对应 ABI 或原生库异常时回到服务端检测。 */
internal class LocalVad(private val trace: (String) -> Unit) : Closeable {
    private var engine: VadWebRTC? = guarded {
        check(CallPcm.INPUT_HZ == 16_000 && CallPcm.INPUT_BYTES == 640)
        VadWebRTC(SampleRate.SAMPLE_RATE_16K, FrameSize.FRAME_SIZE_320, Mode.VERY_AGGRESSIVE)
    }

    fun speech(frame: ByteArray): Boolean {
        val detector = engine ?: return false
        return guarded { detector.isSpeech(frame) } ?: run { close(); false }
    }

    private inline fun <T> guarded(block: () -> T): T? = try { block() }
    catch (e: LinkageError) { trace("vad=unavailable type=" + e.javaClass.simpleName); null }
    catch (e: RuntimeException) { trace("vad=disabled type=" + e.javaClass.simpleName); null }

    override fun close() {
        val detector = engine ?: return
        engine = null
        guarded { detector.close() }
    }
}
