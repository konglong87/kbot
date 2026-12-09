package com.konglong.kbot.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

class ContentBlockSerializationTest {
    @Test
    fun `消息可以往返序列化`() {
        val msg = ChatMessage(
            Role.ASSISTANT,
            listOf(
                ContentBlock.Text("好的"),
                ContentBlock.ToolUse("t1", "phone_tap", buildJsonObject { put("x", JsonPrimitive(10)) }),
                ContentBlock.ToolResult("t1", listOf(ContentBlock.Text("ok")), isError = false),
            ),
        )
        val json = Json.encodeToString(ChatMessage.serializer(), msg)
        assertEquals(msg, Json.decodeFromString(ChatMessage.serializer(), json))
    }
}
