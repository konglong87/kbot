package com.konglong.kbot.core.realtime

import kotlinx.coroutines.*
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

/** Native callbacks must copy incoming buffers. The peer owns RTP and must not capture before startMedia. */
interface RtcPeer : Closeable {
    suspend fun offer(video: Boolean): String
    suspend fun connect(answer: String)
    suspend fun receiveText(): String
    fun sendText(text: String)
    fun startMedia()
    fun mutePlayback(muted: Boolean)
    fun video(jpeg: ByteArray)
}

fun interface RtcPeerFactory {
    fun create(scope: CoroutineScope, trace: (String) -> Unit): RtcPeer
}

class QwenWebRtcProvider(private val signaling: RtcSignaling, private val factory: RtcPeerFactory) : RealtimeCallProvider {
    override val id = "qwen-webrtc"
    override fun supports(request: RealtimeCallRequest) = QwenCall.validWorkspace(request.workspaceId) &&
        RealtimeGateway.validAccess(request.credential)

    override fun create(request: RealtimeCallRequest): RealtimeCallSession {
        require(supports(request))
        return Session(request)
    }

    private inner class Session(private val request: RealtimeCallRequest) : RealtimeCallSession {
        override val capabilities = RealtimeCallCapabilities(true, true, true, true, true)
        private val started = AtomicBoolean()
        private val sharing = request.functions.isNotEmpty()
        private var peer: RtcPeer? = null
        private var ready = false
        private var closed = false
        private var page: Pair<Long, String>? = null
        private var picture: ByteArray? = null
        private var delivered: (Long) -> Unit = {}

        override suspend fun run(runtime: RealtimeCallRuntime, report: (CallPhase) -> Unit) = coroutineScope {
            check(started.compareAndSet(false, true))
            report(CallPhase.CONNECTING)
            val start = monotonicMs()
            val rtc = synchronized(this@Session) {
                check(!closed)
                factory.create(this, runtime.trace).also { peer = it }
            }
            lateinit var control: QwenControl
            control = QwenControl(rtc::receiveText, { rtc.sendText(it.toString()) }, pcm = false) { speaking ->
                if (speaking) publishPage(control)
            }
            try {
                withTimeoutOrNull(SETUP_MS) {
                    val offer = rtc.offer(sharing)
                    runtime.trace("rtc=offer video=$sharing")
                    val answer = signaling.exchange(request, offer)
                    ensureActive()
                    rtc.connect(answer)
                    runtime.trace("rtc=connected")
                    control.configure(request.functions)
                    ensureActive()
                    synchronized(this@Session) {
                        check(!closed)
                        rtc.startMedia()
                        ready = true
                        picture?.let(rtc::video)
                        picture = null
                    }
                } ?: throw CallFailure(CallIssue.TIMEOUT)
                runtime.trace("rtc=ready setupMs=${monotonicMs() - start}")
                Conversation(control, RtpPlayback(rtc), ::monotonicMs, runtime.trace, runtime.executeTool).run(report)
            } finally {
                close()
                runtime.trace("rtc=closed")
            }
        }

        @Synchronized override fun invalidateScreen() {
            page = null
            picture = null
        }
        @Synchronized override fun sendVisualFrame(jpeg: ByteArray) {
            if (!sharing || closed) return
            if (jpeg.size > MAX_IMAGE_BYTES) throw CallFailure(CallIssue.OVERLOAD)
            if (ready) peer?.video(jpeg) else picture = jpeg.copyOf()
        }
        @Synchronized override fun sendScreenContext(revision: Long, text: String) {
            if (sharing && !closed) page = revision to text
        }
        @Synchronized override fun setScreenContextDeliveredListener(listener: (Long) -> Unit) { delivered = listener }
        @Synchronized private fun publishPage(control: QwenControl) {
            val (revision, text) = page ?: return
            control.context(text)
            page = null
            delivered(revision)
        }
        @Synchronized override fun close() {
            if (closed) return
            closed = true
            invalidateScreen()
            delivered = {}
            peer?.close()
            peer = null
        }
    }

    private class RtpPlayback(private val peer: RtcPeer) : ReplyPlayback {
        override val streamsAudio = true
        override var current: String? = null
        override suspend fun begin(id: String, speechEnd: Long?) {
            current = id
            peer.mutePlayback(false)
        }
        override fun enqueue(chunk: CallEvent.Audio): Nothing = throw CallFailure(CallIssue.PROTOCOL)
        override fun finish(id: String) { if (current == id) current = null }
        override suspend fun interrupt() {
            current = null
            peer.mutePlayback(true)
        }
    }
    private companion object {
        const val SETUP_MS = 35_000L
        const val MAX_IMAGE_BYTES = 190 * 1024
    }
}
