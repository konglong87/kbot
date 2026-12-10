package com.konglong.kbot.voice

import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.model.Role
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SpeechPolicyTest {
    private val tool = ContentBlock.ToolUse("t", "phone_tap", JsonObject(emptyMap()))

    @Test
    fun `纯文字的助手消息是最终回复，要念`() {
        assertEquals("好了", SpeechPolicy.spokenText(ChatMessage.assistant("好了")))
    }

    @Test
    fun `带工具调用的助手消息是旁白，不念`() {
        assertNull(SpeechPolicy.spokenText(ChatMessage(Role.ASSISTANT, listOf(ContentBlock.Text("我先打开设置"), tool))))
        assertNull(SpeechPolicy.spokenText(ChatMessage(Role.ASSISTANT, listOf(tool))))
    }

    @Test
    fun `空白文字和用户消息不念`() {
        assertNull(SpeechPolicy.spokenText(ChatMessage.assistant("  \n")))
        assertNull(SpeechPolicy.spokenText(ChatMessage.user("你好")))
    }
}
