package com.konglong.kbot.realtime

import android.content.Context
import com.konglong.kbot.core.realtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.webrtc.*
import org.webrtc.PeerConnection.*
import org.webrtc.RtpTransceiver.RtpTransceiverDirection
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

internal class AndroidRtcFactory(private val context: Context) : RtcPeerFactory {
    override fun create(scope: CoroutineScope, trace: (String) -> Unit): RtcPeer {
        try {
            initialize(context)
            return AndroidRtcPeer(context, scope, trace)
        } catch (_: LinkageError) { throw CallFailure(CallIssue.AUDIO) }
    }

    companion object {
        private var initialized = false
        @Synchronized fun initialize(context: Context) {
            if (initialized) return
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                .setInjectableLogger({ _, _, _ -> }, Logging.Severity.LS_NONE).createInitializationOptions())
            initialized = true
        }
    }
}

/** One Unified Plan connection per attempt. Native callbacks only signal waiters; disposal runs off WebRTC threads. */
internal class AndroidRtcPeer(context: Context, scope: CoroutineScope, private val trace: (String) -> Unit) : RtcPeer {
    private val closed = AtomicBoolean()
    private val ice = CompletableDeferred<Unit>()
    private val connected = CompletableDeferred<Unit>()
    private class Message(val channel: DataChannel, val text: String)
    private val messages = Channel<Message>(MAX_MESSAGES)
    private val channels = CopyOnWriteArrayList<DataChannel>()
    @Volatile private var selected: DataChannel? = null
    private val sound = RtcSound(context, scope, trace) { fail(CallIssue.AUDIO) }
    private var factory: PeerConnectionFactory? = null
    private var pc: PeerConnection? = null
    private lateinit var audioSender: RtpSender
    private var videoSender: RtpSender? = null
    private var audioSource: AudioSource? = null
    private var videoSource: VideoSource? = null
    private var microphone: AudioTrack? = null
    private var screenTrack: VideoTrack? = null

    private fun fail(issue: CallIssue) {
        if (closed.get()) return
        val failure = CallFailure(issue)
        ice.completeExceptionally(failure)
        connected.completeExceptionally(failure)
        messages.close(failure)
    }

    private val observer = object : PeerObserver() {
        override fun onIceGatheringChange(state: IceGatheringState) {
            if (state == IceGatheringState.COMPLETE) ice.complete(Unit)
        }
        override fun onConnectionChange(state: PeerConnectionState) {
            trace("rtc=peer state=$state")
            when (state) {
                PeerConnectionState.CONNECTED -> connected.complete(Unit)
                PeerConnectionState.FAILED, PeerConnectionState.DISCONNECTED, PeerConnectionState.CLOSED -> fail(CallIssue.NETWORK)
                else -> Unit
            }
        }
        override fun onDataChannel(channel: DataChannel) = bind(channel)
    }

    private fun bind(channel: DataChannel) {
        if (closed.get() || channels.size >= MAX_CHANNELS) {
            channel.dispose()
            fail(CallIssue.OVERLOAD)
            return
        }
        channels += channel
        channel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) = Unit
            override fun onStateChange() {
                if (!closed.get() && selected === channel && channel.state() == DataChannel.State.CLOSED) fail(CallIssue.NETWORK)
            }
            override fun onMessage(buffer: DataChannel.Buffer) {
                if (closed.get() || (selected != null && selected !== channel)) return
                val size = buffer.data.remaining()
                if (size !in 1..MAX_MESSAGE_BYTES) return fail(CallIssue.OVERLOAD)
                val text = String(ByteArray(size).also { buffer.data.get(it) }, Charsets.UTF_8)
                if (!messages.trySend(Message(channel, text)).isSuccess) fail(CallIssue.OVERLOAD)
            }
        })
    }

    override suspend fun offer(video: Boolean): String {
        val engine = PeerConnectionFactory.builder().setAudioDeviceModule(sound.module)
            .setVideoEncoderFactory(SoftwareVideoEncoderFactory()).setVideoDecoderFactory(SoftwareVideoDecoderFactory())
            .createPeerConnectionFactory().also { factory = it }
        val config = RTCConfiguration(emptyList()).apply { sdpSemantics = SdpSemantics.UNIFIED_PLAN }
        val connection = engine.createPeerConnection(config, observer)?.also { pc = it } ?: protocolError()
        connection.setAudioRecording(false)
        connection.setAudioPlayout(false)
        audioSender = connection.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO,
            RtpTransceiver.RtpTransceiverInit(RtpTransceiverDirection.SEND_RECV)).sender
        if (video) videoSender = connection.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
            RtpTransceiver.RtpTransceiverInit(RtpTransceiverDirection.SEND_ONLY)).sender
        bind(connection.createDataChannel(EVENT_CHANNEL, DataChannel.Init()))
        val offer = createDescription { connection.createOffer(it, MediaConstraints()) }
        setDescription { connection.setLocalDescription(it, offer) }
        ice.await()
        return connection.localDescription.description
    }

    override suspend fun connect(answer: String) {
        val connection = checkNotNull(pc)
        setDescription { connection.setRemoteDescription(it, SessionDescription(SessionDescription.Type.ANSWER, answer)) }
        connected.await()
    }
    override suspend fun receiveText(): String {
        while (true) {
            val message = messages.receive()
            if (selected == null) selected = message.channel
            if (selected === message.channel) return message.text
        }
    }
    override fun sendText(text: String) {
        val channel = selected ?: protocolError()
        if (channel.bufferedAmount() > MAX_BUFFER_BYTES) throw CallFailure(CallIssue.OVERLOAD)
        if (channel.state() != DataChannel.State.OPEN || !channel.send(DataChannel.Buffer(ByteBuffer.wrap(text.toByteArray()), false)))
            throw CallFailure(CallIssue.NETWORK)
    }

    override fun startMedia() {
        val engine = checkNotNull(factory)
        val source = engine.createAudioSource(MediaConstraints()).also { audioSource = it }
        val mic = engine.createAudioTrack("mic", source).also { microphone = it }
        if (!audioSender.setTrack(mic, false)) throw CallFailure(CallIssue.AUDIO)
        videoSender?.let { sender ->
            val video = engine.createVideoSource(true).also { videoSource = it }
            val track = engine.createVideoTrack("screen", video).also { screenTrack = it }
            if (!sender.setTrack(track, false)) protocolError()
            video.capturerObserver.onCapturerStarted(true)
        }
        sound.mute(true)
        checkNotNull(pc).apply { setAudioPlayout(true); setAudioRecording(true) }
        trace("rtc=media video=${screenTrack != null}")
    }
    override fun mutePlayback(muted: Boolean) = sound.mute(muted)
    override fun video(jpeg: ByteArray) {
        val observer = videoSource?.capturerObserver ?: return
        val frame = ScreenVideo.decode(jpeg) ?: return
        try { observer.onFrameCaptured(frame) } finally { frame.release() }
    }
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        messages.cancel()
        ice.cancel(); connected.cancel()
        pc?.close()
        channels.forEach { it.unregisterObserver(); it.dispose() }
        channels.clear()
        videoSource?.capturerObserver?.onCapturerStopped()
        pc?.dispose()
        microphone?.dispose(); screenTrack?.dispose()
        audioSource?.dispose(); videoSource?.dispose()
        factory?.dispose()
        sound.close()
        trace("rtc=released")
    }
    private companion object {
        const val EVENT_CHANNEL = "oai-events"
        const val MAX_MESSAGES = 128
        const val MAX_MESSAGE_BYTES = 256 * 1024
        const val MAX_BUFFER_BYTES = 512 * 1024L
        const val MAX_CHANNELS = 2
    }
}

internal abstract class PeerObserver : PeerConnection.Observer {
    override fun onSignalingChange(state: SignalingState) = Unit
    override fun onIceConnectionChange(state: IceConnectionState) = Unit
    override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
    override fun onIceCandidate(candidate: IceCandidate) = Unit
    override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit
    override fun onAddStream(stream: MediaStream) = Unit
    override fun onRemoveStream(stream: MediaStream) = Unit
    override fun onRenegotiationNeeded() = Unit
}

private fun protocolError(): Nothing = throw CallFailure(CallIssue.PROTOCOL)
internal suspend fun createDescription(start: (SdpObserver) -> Unit): SessionDescription =
    description { start(it) } ?: protocolError()
internal suspend fun setDescription(start: (SdpObserver) -> Unit) { description(start) }
private suspend fun description(start: (SdpObserver) -> Unit): SessionDescription? {
    val result = CompletableDeferred<SessionDescription?>()
    start(object : SdpObserver {
        override fun onCreateSuccess(sdp: SessionDescription) { result.complete(sdp) }
        override fun onSetSuccess() { result.complete(null) }
        override fun onCreateFailure(reason: String) { result.completeExceptionally(CallFailure(CallIssue.PROTOCOL)) }
        override fun onSetFailure(reason: String) = onCreateFailure(reason)
    })
    return result.await()
}
