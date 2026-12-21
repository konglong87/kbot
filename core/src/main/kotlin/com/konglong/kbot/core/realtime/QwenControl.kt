package com.konglong.kbot.core.realtime

import kotlinx.serialization.json.*
import java.util.Base64

/** Shared ordered JSON control plane. RTP never accepts audio deltas or PCM configuration. */
internal class QwenControl(
    private val read: suspend () -> String,
    private val transmit: (JsonObject) -> Unit,
    private val pcm: Boolean,
    private val speech: (Boolean) -> Unit,
) : CallControl {
    private var cancelId: String? = null
    private var sequence = 0L

    suspend fun configure(functions: List<RealtimeFunction>) {
        if (next().field("type") != "session.created") invalid()
        transmit(config(functions, pcm))
        if (next().field("type") != "session.updated") invalid()
    }

    fun context(text: String) = transmit(contextEvent(text.take(MAX_SCREEN_CONTEXT_CHARS)))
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
            val text = read()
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
                "input_audio_buffer.speech_started" -> { speech(true); return CallEvent.SpeechStarted }
                "input_audio_buffer.speech_stopped" -> { speech(false); return CallEvent.SpeechEnded }
                "response.created" -> return CallEvent.Reply(json.response().field("id"))
                "response.function_call_arguments.done" -> {
                    val callId = json.field("call_id")
                    val name = json.field("name")
                    val arguments = json.field("arguments")
                    if (callId.length > MAX_ID_CHARS || !FUNCTION_NAME.matches(name) || arguments.length > MAX_TOOL_ARGUMENT_CHARS) invalid()
                    try { Json.parseToJsonElement(arguments).jsonObject } catch (_: Exception) { invalid() }
                    return CallEvent.ToolCall(callId, json.field("response_id"), name, arguments)
                }
                "response.audio.delta" -> {
                    if (!pcm) invalid()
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

    private companion object {
        private const val MAX_TOOL_ARGUMENT_CHARS = 16 * 1024
        private const val MAX_TOOL_OUTPUT_CHARS = 8_000
        private const val MAX_SCREEN_CONTEXT_CHARS = 12_000
        private const val MAX_ID_CHARS = 256
        private val FUNCTION_NAME = Regex("[a-zA-Z0-9_-]{1,64}")
        private fun config(functions: List<RealtimeFunction>, pcm: Boolean) = buildJsonObject {
            put("type", "session.update")
            putJsonObject("session") {
                putJsonArray("modalities") { add("text"); add("audio") }
                put("instructions", if (functions.isEmpty())
                    "你是 KBot，简短自然地用中文对话。本通话只能听到语音，不能读屏或操作手机。"
                else "你是 KBot 手机助手。仅基于用户明确授权的当前屏幕上下文回答。仅通过已声明的手机工具操作。发送、支付、删除、账号和权限等敏感动作必须等待本地用户确认；遇到过期屏幕或工具失败时先重新读取，绝不盲目重试。")
                if (functions.isNotEmpty()) putJsonArray("tools") { functions.forEach { add(it.qwenWireValue()) } }
                putJsonObject("turn_detection") { put("type", "server_vad") }
                if (pcm) putJsonObject("audio") {
                    putJsonObject("input") {
                        putJsonObject("format") { put("type", "pcm"); put("sample_rate", CallPcm.INPUT_HZ) }
                    }
                    putJsonObject("output") {
                        putJsonObject("format") { put("type", "pcm"); put("sample_rate", CallPcm.OUTPUT_HZ) }
                    }
                }
            }
        }
    }
}
