package com.konglong.kbot.realtime

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import com.konglong.kbot.core.realtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Test
import org.webrtc.*
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** Emulator only: no external signaling, STUN, device screen or stored audio. Run with host audio disabled. */
class RtcLoopbackTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val ice = CompletableDeferred<Unit>()
    private val remote = CompletableDeferred<DataChannel>()
    private val received = Channel<String>(16)
    private val decoded = CompletableDeferred<Int>()
    private val observer = object : PeerObserver() {
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
            if (state == PeerConnection.IceGatheringState.COMPLETE) ice.complete(Unit)
        }
        override fun onTrack(transceiver: RtpTransceiver) {
            (transceiver.receiver.track() as? VideoTrack)?.addSink { decoded.complete(it.buffer.width) }
        }
        override fun onDataChannel(channel: DataChannel) {
            channel.registerObserver(object : DataChannel.Observer {
                override fun onBufferedAmountChange(previous: Long) = Unit
                override fun onStateChange() {
                    if (channel.state() == DataChannel.State.OPEN) remote.complete(channel)
                }
                override fun onMessage(buffer: DataChannel.Buffer) {
                    received.trySend(String(ByteArray(buffer.data.remaining()).also { buffer.data.get(it) }))
                }
            })
            if (channel.state() == DataChannel.State.OPEN) remote.complete(channel)
        }
    }

    private suspend fun answer(pc: PeerConnection, offer: String): String {
        assertTrue(offer.contains("m=audio") && offer.contains("m=video") && offer.contains("m=application"))
        setDescription { pc.setRemoteDescription(it, SessionDescription(SessionDescription.Type.OFFER, offer)) }
        val answer = createDescription { pc.createAnswer(it, MediaConstraints()) }
        setDescription { pc.setLocalDescription(it, answer) }
        ice.await()
        return pc.localDescription.description
    }
    private fun DataChannel.post(json: String) {
        assertTrue(send(DataChannel.Buffer(ByteBuffer.wrap(json.toByteArray()), false)))
    }
    private suspend fun audioPackets(pc: PeerConnection): Long {
        val count = CompletableDeferred<Long>()
        pc.getStats { report: RTCStatsReport ->
            count.complete(report.statsMap.values.filter { it.type == "inbound-rtp" && it.members["kind"] == "audio" }
                .sumOf { (it.members["packetsReceived"] as? Number)?.toLong() ?: 0L })
        }
        return count.await()
    }
    @Test fun negotiatesAndTransfersSyntheticScreenAudioAndTools() = runBlocking {
        check(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.MODEL.contains("sdk", true))
        AndroidRtcFactory.initialize(context)
        val engine = PeerConnectionFactory.builder().setVideoEncoderFactory(SoftwareVideoEncoderFactory())
            .setVideoDecoderFactory(SoftwareVideoDecoderFactory()).createPeerConnectionFactory()
        val pc = checkNotNull(engine.createPeerConnection(PeerConnection.RTCConfiguration(emptyList()), observer))
        pc.setAudioPlayout(false); pc.setAudioRecording(false)
        val provider = QwenWebRtcProvider(RtcSignaling { _, offer -> answer(pc, offer) }, AndroidRtcFactory(context))
        val session = provider.create(RealtimeCallRequest("test", "kb-" + "x".repeat(32), listOf(
            RealtimeFunction("read_screen", "fixture", JsonObject(emptyMap())))))
        val phases = Channel<CallPhase>(16)
        val runtime = object : RealtimeCallRuntime {
            override val trace: (String) -> Unit = { android.util.Log.d("KBotRtcTest", it) }
            override val createPcmAudio: (suspend () -> DuplexAudio)? = null
            override val executeTool: suspend (CallEvent.ToolCall) -> String = { "fixture-ok" }
        }
        val job = launch(Dispatchers.IO) { session.run(runtime) { phases.trySend(it) } }
        try {
            withTimeout(40_000) {
                val channel = remote.await()
                channel.post("""{"type":"session.created"}""")
                assertTrue(received.receive().contains("session.update"))
                assertEquals(CallPhase.CONNECTING, phases.receive())
                assertTrue(phases.tryReceive().isFailure)
                channel.post("""{"type":"session.updated"}""")
                assertEquals(CallPhase.LISTENING, phases.receive())
                val jpg = ByteArrayOutputStream()
                Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888).apply {
                    eraseColor(Color.BLUE); compress(Bitmap.CompressFormat.JPEG, 80, jpg); recycle()
                }
                repeat(5) { session.sendVisualFrame(jpg.toByteArray()); delay(250) }
                assertEquals(320, decoded.await())
                assertTrue("no inbound audio RTP", audioPackets(pc) > 0)
                session.sendScreenContext(7, "blue fixture")
                channel.post("""{"type":"input_audio_buffer.speech_started"}""")
                assertTrue(received.receive().contains("blue fixture"))
                channel.post("""{"type":"input_audio_buffer.speech_stopped"}""")
                channel.post("""{"type":"response.created","response":{"id":"r"}}""")
                channel.post("""{"type":"response.function_call_arguments.done","response_id":"r","call_id":"c","name":"read_screen","arguments":"{}"}""")
                channel.post("""{"type":"response.done","response":{"id":"r"}}""")
                assertTrue(received.receive().contains("fixture-ok"))
                assertTrue(received.receive().contains("response.create"))
            }
        } finally {
            withContext(NonCancellable) {
                job.cancelAndJoin(); session.close()
                if (remote.isCompleted) remote.await().apply { unregisterObserver(); dispose() }
                pc.dispose(); engine.dispose()
            }
        }
    }
}
