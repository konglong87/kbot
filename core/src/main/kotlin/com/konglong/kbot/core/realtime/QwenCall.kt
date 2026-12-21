package com.konglong.kbot.core.realtime

import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.*
import okhttp3.*
import java.util.Base64
import java.util.concurrent.TimeUnit

/** 仅接受单个 DNS 标签。凭证不能跟随重定向或发送到用户提供的任意 URL。 */
class QwenCall internal constructor(
    private val request: Request,
    private val functions: List<RealtimeFunction> = emptyList(),
) : CallTransport {
    constructor(workspace: String, token: String, functions: List<RealtimeFunction> = emptyList()) :
        this(requestFor(workspace, token), functions)

    private val incoming = Channel<String>(MAX_EVENTS)
    private var socket: WebSocket? = null
    private val control = QwenControl(incoming::receive, ::transmit, pcm = true) { speaking ->
        synchronized(this) {
            userSpeaking = speaking
            if (speaking) {
                flushPendingContext()
                flushPendingVisual()
            }
        }
    }
    @Volatile private var audioStarted = false
    @Volatile private var sessionReady = false
    @Volatile private var userSpeaking = false
    private data class PendingContext(val revision: Long, val text: String)
    private var pendingContext: PendingContext? = null
    @Volatile private var contextDelivered: (Long) -> Unit = {}
    private var pendingVisual: ByteArray? = null
    private val listener = object : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            if (text.length > MAX_EVENT_CHARS || incoming.trySend(text).isFailure) {
                incoming.close(CallFailure(CallIssue.OVERLOAD))
                webSocket.cancel()
            }
        }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val issue = when (response?.code) {
                401, 403 -> CallIssue.AUTH
                429 -> CallIssue.OVERLOAD
                in 300..499 -> CallIssue.PROTOCOL
                else -> CallIssue.NETWORK
            }
            incoming.close(CallFailure(issue))
        }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            incoming.close(CallFailure(CallIssue.NETWORK))
            webSocket.close(1000, null)
        }
    }

    override suspend fun open() {
        check(socket == null)
        socket = client.newWebSocket(request, listener)
        control.configure(functions)
        synchronized(this) {
            sessionReady = true
            // Screen messages are held until the user starts a turn.
        }
    }

    @Synchronized
    override fun send(frame: ByteArray) {
        require(frame.size == CallPcm.INPUT_BYTES)
        if (!sessionReady) throw CallFailure(CallIssue.PROTOCOL)
        transmit(buildJsonObject {
            put("type", "input_audio_buffer.append")
            put("audio", Base64.getEncoder().encodeToString(frame))
        })
        audioStarted = true
        flushPendingVisual()
    }

    private fun transmit(event: JsonObject) {
        val ws = socket ?: throw CallFailure(CallIssue.NETWORK)
        if (ws.queueSize() > MAX_OUTBOUND_BYTES) throw CallFailure(CallIssue.OVERLOAD)
        if (!ws.send(event.toString())) throw CallFailure(CallIssue.NETWORK)
    }

    @Synchronized
    fun invalidateScreen() {
        pendingContext = null
        pendingVisual = null
    }

    @Synchronized
    override fun sendScreenContext(revision: Long, text: String) {
        // Keep only the newest page. Send it with the next user utterance, not as a stream of chat turns.
        pendingContext = PendingContext(revision, text.take(MAX_SCREEN_CONTEXT_CHARS))
    }

    override fun setScreenContextDeliveredListener(listener: (Long) -> Unit) {
        contextDelivered = listener
    }

    private fun flushPendingContext() {
        pendingContext?.let {
            control.context(it.text)
            pendingContext = null
            contextDelivered(it.revision)
        }
    }

    private fun flushPendingVisual() {
        if (!audioStarted || !userSpeaking) return
        pendingVisual?.let { sendVisualNow(it); pendingVisual = null }
    }

    @Synchronized
    override fun sendVisualFrame(jpeg: ByteArray) {
        if (jpeg.size > MAX_IMAGE_BYTES || !isJpeg(jpeg)) throw CallFailure(CallIssue.PROTOCOL)
        if (!sessionReady || !audioStarted || !userSpeaking) {
            pendingVisual = jpeg.copyOf()
            return
        }
        sendVisualNow(jpeg)
    }

    private fun sendVisualNow(jpeg: ByteArray) {
        transmit(buildJsonObject {
            put("type", "input_image_buffer.append")
            put("image", Base64.getEncoder().encodeToString(jpeg))
        })
    }

    override fun sendToolOutput(callId: String, output: String) = control.sendToolOutput(callId, output)
    override fun requestResponse() = control.requestResponse()
    override fun cancelReply() = control.cancelReply()
    override suspend fun receive() = control.receive()

    @Synchronized
    override fun close() {
        sessionReady = false
        audioStarted = false
        userSpeaking = false
        pendingContext = null
        contextDelivered = {}
        pendingVisual = null
        socket?.cancel() // 挂断时丢弃未发出的录音
        incoming.cancel()
    }

    companion object {
        private const val MAX_EVENTS = 128
        private const val MAX_EVENT_CHARS = 256 * 1024
        private const val MAX_OUTBOUND_BYTES = 512 * 1024L
        private const val MAX_IMAGE_BYTES = 190 * 1024
        private const val MAX_SCREEN_CONTEXT_CHARS = 12_000
        private const val MODEL = "qwen3.8-omni-flash-realtime"
        private val label = Regex("[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?")
        fun validWorkspace(id: String) = label.matches(id)
        fun validTemporaryToken(token: String) = token.startsWith(TEMP_TOKEN_PREFIX) &&
            token.length in (TEMP_TOKEN_PREFIX.length + 1)..MAX_TOKEN_CHARS && token.all { it.code in 33..126 }
        private const val MAX_TOKEN_CHARS = 1024
        private const val TEMP_TOKEN_PREFIX = "st-"
        private val client by lazy {
            OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .pingInterval(15, TimeUnit.SECONDS).build()
        }
        internal fun requestFor(id: String, token: String): Request {
            require(validWorkspace(id) && validTemporaryToken(token))
            return Request.Builder().url("wss://$id.cn-beijing.maas.aliyuncs.com/api-ws/v1/realtime?model=$MODEL")
                .header("Authorization", "Bearer $token").build()
        }
        private fun isJpeg(bytes: ByteArray) = bytes.size >= 4 && bytes[0] == 0xff.toByte() &&
            bytes[1] == 0xd8.toByte() && bytes[bytes.lastIndex - 1] == 0xff.toByte() && bytes.last() == 0xd9.toByte()
    }
}
