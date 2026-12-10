package com.konglong.kbot.remote.api

import com.konglong.kbot.core.event.KbotEvent
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 把进程内事件翻成 WebSocket 推给网页的 JSON 文本。协议见 remote/README.md。 */
object EventEncoder {
    fun encode(e: KbotEvent): String? = when (e) {
        is KbotEvent.StateChanged -> obj("state", e.sessionId) {
            put("from", e.from.name)
            put("to", e.to.name)
            put("reason", e.reason)
        }
        is KbotEvent.TextDelta -> obj("text_delta", e.sessionId) { put("text", e.text) }
        is KbotEvent.MessageAppended -> obj("message", e.sessionId) { put("role", e.message.role.name.lowercase()) }
        is KbotEvent.ToolStarted -> obj("tool_started", e.sessionId) {
            put("toolUseId", e.toolUseId)
            put("name", e.name)
            put("summary", e.summary)
        }
        is KbotEvent.ToolFinished -> obj("tool_finished", e.sessionId) {
            put("toolUseId", e.toolUseId)
            put("name", e.name)
            put("ok", e.ok)
            put("summary", e.summary)
        }
        is KbotEvent.Progress -> obj("progress", e.sessionId) {
            put("step", e.step)
            put("maxSteps", e.maxSteps)
            put("note", e.note)
        }
        is KbotEvent.ConfirmationRequested -> obj("confirmation", e.sessionId) {
            put("requestId", e.request.id)
            put("kind", e.request.kind.name)
            put("summary", e.request.summary)
        }
        is KbotEvent.ConfirmationResolved -> obj("confirmation_resolved", e.sessionId) {
            put("requestId", e.requestId)
            put("approved", e.approved)
        }
        is KbotEvent.DisplayOccupancyChanged -> buildJsonObject { put("type", "display") }.toString()
    }

    fun simple(type: String): String = buildJsonObject { put("type", type) }.toString()

    private inline fun obj(type: String, sessionId: String, extra: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): String =
        buildJsonObject {
            put("type", type)
            put("sessionId", sessionId)
            extra()
        }.toString()
}
