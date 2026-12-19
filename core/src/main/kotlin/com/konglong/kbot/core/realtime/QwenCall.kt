package com.konglong.kbot.core.realtime

import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.*
import okhttp3.*
import java.util.Base64
import java.util.concurrent.TimeUnit

/** 仅接受单个 DNS 标签。凭证不能跟随重定向或发送到用户提供的任意 URL。 */
class QwenCall internal constructor(private val request: Request) : CallTransport {
    constructor(workspace: String, token: String) : this(requestFor(workspace, token))

    private val incoming = Channel<String>(MAX_EVENTS)
    private var socket: WebSocket? = null
    private var cancelId: String? = null
    private var sequence = 0L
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
        transmit(config)
        if (next().field("type") != "session.updated") invalid()
    }

    override fun send(frame: ByteArray) {
        require(frame.size == CallPcm.INPUT_BYTES)
        transmit(buildJsonObject {
            put("type", "input_audio_buffer.append")
            put("audio", Base64.getEncoder().encodeToString(frame))
        })
    }

    private fun transmit(event: JsonObject) {
        val ws = socket ?: throw CallFailure(CallIssue.NETWORK)
        if (ws.queueSize() > MAX_OUTBOUND_BYTES) throw CallFailure(CallIssue.OVERLOAD)
        if (!ws.send(event.toString())) throw CallFailure(CallIssue.NETWORK)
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
                "input_audio_buffer.speech_started" -> return CallEvent.SpeechStarted
                "input_audio_buffer.speech_stopped" -> return CallEvent.SpeechEnded
                "response.created" -> return CallEvent.Reply(json.response().field("id"))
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

    override fun close() {
        socket?.cancel() // 挂断时丢弃未发出的录音
        incoming.cancel()
    }

    companion object {
        private const val MAX_EVENTS = 128
        private const val MAX_EVENT_CHARS = 256 * 1024
        private const val MAX_OUTBOUND_BYTES = 64 * 1024L
        private const val MODEL = "qwen3.8-omni-flash-realtime"
        private val label = Regex("[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?")
        fun validWorkspace(id: String) = label.matches(id)
        private val client by lazy {
            OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .pingInterval(15, TimeUnit.SECONDS).build()
        }
        internal fun requestFor(id: String, token: String): Request {
            require(validWorkspace(id) && token.isNotBlank() && token.all { it.code in 33..126 })
            return Request.Builder().url("wss://$id.cn-beijing.maas.aliyuncs.com/api-ws/v1/realtime?model=$MODEL")
                .header("Authorization", "Bearer $token").build()
        }
        private val config = buildJsonObject {
            put("type", "session.update")
            putJsonObject("session") {
                putJsonArray("modalities") { add("text"); add("audio") }
                put("instructions", "你是 KBot，简短自然地用中文对话。本通话只能听到语音，不能读屏或操作手机。")
                putJsonObject("turn_detection") { put("type", "semantic_vad") }
                putJsonObject("audio") {
                    putJsonObject("input") { put("format", pcm(CallPcm.INPUT_HZ)) }
                    putJsonObject("output") { put("format", pcm(CallPcm.OUTPUT_HZ)) }
                }
            }
        }
        private fun pcm(hz: Int) = buildJsonObject { put("type", "pcm"); put("sample_rate", hz) }
    }
}
