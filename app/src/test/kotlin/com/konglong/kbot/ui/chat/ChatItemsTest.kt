package com.konglong.kbot.ui.chat

import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.model.Role
import com.konglong.kbot.core.repo.StoredMessage
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChatItemsTest {
    private fun stored(vararg messages: ChatMessage) =
        messages.mapIndexed { i, m -> StoredMessage(i + 1L, SID, i + 1L, m, 0) }

    private fun toolUse(id: String, name: String = "tap", x: Int = 1) =
        ContentBlock.ToolUse(id, name, buildJsonObject { put("x", x) })

    private fun toolResult(id: String, text: String, error: Boolean = false) =
        ChatMessage(Role.USER, listOf(ContentBlock.ToolResult(id, listOf(ContentBlock.Text(text)), error)))

    @Test
    fun `普通对话按角色分成用户和助手`() {
        val items = buildChatItems(stored(ChatMessage.user("你好"), ChatMessage.assistant("嗨")))
        assertEquals(2, items.size)
        assertEquals("你好", assertIs<ChatItem.User>(items[0]).text)
        assertEquals("嗨", assertIs<ChatItem.Assistant>(items[1]).text)
    }

    @Test
    fun `工具调用和结果按 id 配对，不会变成用户消息`() {
        val items = buildChatItems(
            stored(
                ChatMessage.user("点一下"),
                ChatMessage(Role.ASSISTANT, listOf(ContentBlock.Text("好的"), toolUse("t1"))),
                toolResult("t1", "已点击"),
                ChatMessage.assistant("完成"),
            ),
        )
        assertEquals(4, items.size)
        val group = assertIs<ChatItem.ToolGroup>(items[2])
        assertEquals("tap", group.steps.single().name)
        assertEquals("已点击", group.steps.single().result?.text)
    }

    @Test
    fun `连续的工具步骤收成一组，中间有文字就断开`() {
        val items = buildChatItems(
            stored(
                ChatMessage(Role.ASSISTANT, listOf(toolUse("a"))), toolResult("a", "ok"),
                ChatMessage(Role.ASSISTANT, listOf(toolUse("b"))), toolResult("b", "ok"),
                ChatMessage.assistant("中间说一句"),
                ChatMessage(Role.ASSISTANT, listOf(toolUse("c"))), toolResult("c", "ok"),
            ),
        )
        assertEquals(3, items.size)
        assertEquals(listOf("a", "b"), assertIs<ChatItem.ToolGroup>(items[0]).steps.map { it.toolUseId })
        assertIs<ChatItem.Assistant>(items[1])
        assertEquals(listOf("c"), assertIs<ChatItem.ToolGroup>(items[2]).steps.map { it.toolUseId })
    }

    @Test
    fun `同一条助手消息里并行的多个调用在一组，结果各归各的`() {
        val items = buildChatItems(
            stored(
                ChatMessage(Role.ASSISTANT, listOf(toolUse("a"), toolUse("b"))),
                ChatMessage(Role.USER, listOf(
                    ContentBlock.ToolResult("b", listOf(ContentBlock.Text("B失败")), true),
                    ContentBlock.ToolResult("a", listOf(ContentBlock.Text("A好"))),
                )),
            ),
        )
        val steps = assertIs<ChatItem.ToolGroup>(items.single()).steps
        assertEquals("A好", steps[0].result?.text)
        assertEquals(true, steps[1].result?.isError)
    }

    @Test
    fun `没有结果的调用 result 为 null`() {
        val items = buildChatItems(stored(ChatMessage(Role.ASSISTANT, listOf(toolUse("a")))))
        assertNull(assertIs<ChatItem.ToolGroup>(items.single()).steps.single().result)
    }

    @Test
    fun `工具结果里的图片保留，预览显示图片标记`() {
        val img = ContentBlock.Image("image/png", "AAAA")
        val items = buildChatItems(
            stored(
                ChatMessage(Role.ASSISTANT, listOf(toolUse("a", "screenshot"))),
                ChatMessage(Role.USER, listOf(ContentBlock.ToolResult("a", listOf(img)))),
            ),
        )
        val result = assertIs<ChatItem.ToolGroup>(items.single()).steps.single().result!!
        assertEquals(listOf(img), result.images)
        assertEquals("［图片］", result.preview)
    }

    @Test
    fun `找不到对应调用的结果也显示，不丢`() {
        val items = buildChatItems(stored(toolResult("ghost", "孤儿结果")))
        assertEquals("孤儿结果", assertIs<ChatItem.ToolGroup>(items.single()).steps.single().result?.text)
    }

    @Test
    fun `用户消息里文字和图片并成一项，不管谁在前`() {
        val img = ContentBlock.Image("image/jpeg", "AAAA")
        val a = buildChatItems(stored(ChatMessage(Role.USER, listOf(ContentBlock.Text("看图"), img))))
        val b = buildChatItems(stored(ChatMessage(Role.USER, listOf(img, ContentBlock.Text("看图")))))
        for (items in listOf(a, b)) {
            val u = assertIs<ChatItem.User>(items.single())
            assertEquals("看图", u.text)
            assertEquals(listOf(img), u.images)
        }
    }

    @Test
    fun `摘要优先用事件给的，否则按工具名和参数翻成短句`() {
        val msgs = stored(ChatMessage(Role.ASSISTANT, listOf(toolUse("a", x = 5))))
        assertEquals("点击", assertIs<ChatItem.ToolGroup>(buildChatItems(msgs).single()).steps.single().summary)
        assertEquals(
            "点击「发送」",
            assertIs<ChatItem.ToolGroup>(buildChatItems(msgs, mapOf("a" to "点击「发送」")).single()).steps.single().summary,
        )
    }

    @Test
    fun `空白文字不产生项，key 唯一`() {
        val items = buildChatItems(stored(ChatMessage.assistant("  "), ChatMessage.user("a"), ChatMessage.assistant("b")))
        assertEquals(2, items.size)
        assertEquals(items.size, items.map { it.key }.toSet().size)
    }

    @Test
    fun `参数摘要：过长截断，嵌套的简写`() {
        assertEquals("", summarizeToolInput(JsonObject(emptyMap())))
        val long = buildJsonObject { put("text", "x".repeat(200)) }
        assertTrue(summarizeToolInput(long).length <= 60)
        val nested = buildJsonObject { put("a", JsonArray(emptyList())); put("b", buildJsonObject { put("c", 1) }) }
        assertEquals("a=[0项]，b={…}", summarizeToolInput(nested))
    }

    @Test
    fun `缩放：长边超限等比缩，小图不放大`() {
        assertEquals(1568 to 784, scaledSize(3136, 1568))
        assertEquals(784 to 1568, scaledSize(1000 * 3136 / 4000, 2000 * 3136 / 4000))
        assertEquals(800 to 600, scaledSize(800, 600))
        assertEquals(1568 to 1568, scaledSize(1568, 1568))
        assertEquals(1568 to 1, scaledSize(100000, 64))
    }
}
