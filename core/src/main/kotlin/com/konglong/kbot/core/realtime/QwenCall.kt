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
    private var cancelId: String? = null
    private var sequence = 0L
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
            val auth = response?.code in listOf(401, 403)
            incoming.close(CallFailure(if (auth) CallIssue.AUTH else CallIssue.NETWORK))
        }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            incoming.close(CallFailure(CallIssue.NETWORK))
            webSocket.close(1000, null)
        }
    }

    override suspend fun open() {
        check(socket == null)
        socket = client.newWebSocket(request, listener)
        if (next().field("type") != "session.created") invalid()
        transmit(config(functions))
        if (next().field("type") != "session.updated") invalid()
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
            transmit(contextEvent(it.text))
            pendingContext = null
            contextDelivered(it.revision)
        }
    }

    private fun flushPendingVisual() {
        if (!audioStarted || !userSpeaking) return
        pendingVisual?.let { sendVisualNow(it); pendingVisual = null }
    }

    private fun contextEvent(text: String) = buildJsonObject {
        put("type", "conversation.item.create")
        putJsonObject("item") {
            put("type", "message")
            put("role", "user")
            putJsonArray("content") {
                add(buildJsonObject { put("type", "input_text"); put("text", "用户授权的当前屏幕 UI：\n$text") })
            }
        }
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

    override fun sendToolOutput(callId: String, output: String) {
        require(callId.isNotBlank() && callId.length <= MAX_ID_CHARS)
        val safeOutput = output.take(MAX_TOOL_OUTPUT_CHARS)
        transmit(buildJsonObject {
            put("type", "conversation.item.create")
            putJsonObject("item") {
                put("type", "function_call_output")
                put("call_id", callId)
                put("output", safeOutput)
            }
        })
    }

    override fun requestResponse() {
        transmit(buildJsonObject { put("type", "response.create") })
    }

    override fun cancelReply() {
        cancelId = "stop_" + ++sequence
        transmit(buildJsonObject { put("type", "response.cancel"); put("event_id", cancelId) })
    }

    private suspend fun next(): JsonObject {
        while (true) {
            val text = incoming.receive()
            val json = try { Json.parseToJsonElement(text).jsonObject } catch (_: Exception) { invalid() }
            if (json.field("type") != "error") return json
            val error = json["error"] as? JsonObject
            // VAD 可能已先结束旧回答，只忽略确切对应本次取消请求的错误。
            if (cancelId != null && error?.get("event_id")?.jsonPrimitive?.content == cancelId) {
                cancelId = null
                continue
            }
            invalid()
        }
    }

    override suspend fun receive(): CallEvent {
        while (true) {
            val json = next()
            when (json.field("type")) {
                "input_audio_buffer.speech_started" -> {
                    synchronized(this) {
                        userSpeaking = true
                        flushPendingContext()
                        flushPendingVisual()
                    }
                    return CallEvent.SpeechStarted
                }
                "input_audio_buffer.speech_stopped" -> {
                    userSpeaking = false
                    return CallEvent.SpeechEnded
                }
                "response.created" -> return CallEvent.Reply(json.response().field("id"))
                "response.function_call_arguments.done" -> {
                    val callId = json.field("call_id")
                    val name = json.field("name")
                    val arguments = json.field("arguments")
                    if (arguments.length > MAX_TOOL_ARGUMENT_CHARS) invalid()
                    try { Json.parseToJsonElement(arguments).jsonObject } catch (_: Exception) { invalid() }
                    return CallEvent.ToolCall(callId, json.field("response_id"), name, arguments)
                }
                "response.audio.delta" -> {
                    val pcm = try { Base64.getDecoder().decode(json.field("delta")) }
                    catch (_: IllegalArgumentException) { invalid() }
                    if (pcm.isEmpty() || pcm.size % 2 != 0) invalid()
                    return CallEvent.Audio(json.field("response_id"), pcm)
                }
                "response.done" -> {
                    val response = json.response()
                    if (response["status"]?.jsonPrimitive?.content == "failed") invalid()
                    return CallEvent.Done(response.field("id"))
                }
            }
        }
    }

    private fun JsonObject.response() = this["response"] as? JsonObject ?: invalid()
    private fun JsonObject.field(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }
        ?.content?.takeIf { it.isNotBlank() } ?: invalid()
    private fun invalid(): Nothing = throw CallFailure(CallIssue.PROTOCOL)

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
        private const val MAX_TOOL_ARGUMENT_CHARS = 16 * 1024
        private const val MAX_TOOL_OUTPUT_CHARS = 8_000
        private const val MAX_SCREEN_CONTEXT_CHARS = 12_000
        private const val MAX_ID_CHARS = 256
        private const val MODEL = "qwen3.8-omni-flash-realtime"
        private val label = Regex("[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?")
        fun validWorkspace(id: String) = label.matches(id)
        fun validTemporaryToken(token: String) = token.startsWith(TEMP_TOKEN_PREFIX) &&
            token.isNotBlank() && token.all { it.code in 33..126 }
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
        private fun config(functions: List<RealtimeFunction>) = buildJsonObject {
            put("type", "session.update")
            putJsonObject("session") {
                putJsonArray("modalities") { add("text"); add("audio") }
                put("instructions", if (functions.isEmpty())
                    "你是 KBot，简短自然地用中文对话。本通话只能听到语音，不能读屏或操作手机。"
                else "你是 KBot 手机助手。仅基于用户明确授权的当前屏幕上下文回答。仅通过已声明的手机工具操作。发送、支付、删除、账号和权限等敏感动作必须等待本地用户确认；遇到过期屏幕或工具失败时先重新读取，绝不盲目重试。")
                if (functions.isNotEmpty()) putJsonArray("tools") { functions.forEach { add(it.qwenWireValue()) } }
                putJsonObject("turn_detection") { put("type", "server_vad") }
                putJsonObject("audio") {
                    putJsonObject("input") {
                        putJsonObject("format") { put("type", "pcm"); put("sample_rate", CallPcm.INPUT_HZ) }
                    }
                    putJsonObject("output") {
                        putJsonObject("format") { put("type", "pcm"); put("sample_rate", CallPcm.OUTPUT_HZ) }
                    }
                }
            }
        }
        private fun isJpeg(bytes: ByteArray) = bytes.size >= 4 && bytes[0] == 0xff.toByte() &&
            bytes[1] == 0xd8.toByte() && bytes[bytes.lastIndex - 1] == 0xff.toByte() && bytes.last() == 0xd9.toByte()
    }
}
