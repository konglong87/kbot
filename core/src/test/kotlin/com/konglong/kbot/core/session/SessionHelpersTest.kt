package com.konglong.kbot.core.session

import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.model.ModelException
import com.konglong.kbot.core.model.Role
import com.konglong.kbot.core.testsupport.testBot
import com.konglong.kbot.core.testsupport.toolUse
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SessionHelpersTest {
    private fun result(id: String) = ContentBlock.ToolResult(id, listOf(ContentBlock.Text("ok")))

    @Test
    fun `完整的历史原样返回`() {
        val history = listOf(
            ChatMessage.user("hi"),
            ChatMessage(Role.ASSISTANT, listOf(toolUse("a", "tap"))),
            ChatMessage(Role.USER, listOf(result("a"))),
            ChatMessage.assistant("好"),
        )
        assertEquals(history, repairDanglingToolUses(history))
    }

    @Test
    fun `结尾缺结果时补一条用户消息`() {
        val history = listOf(ChatMessage.user("hi"), ChatMessage(Role.ASSISTANT, listOf(toolUse("a", "tap"), toolUse("b", "tap"))))
        val fixed = repairDanglingToolUses(history)
        assertEquals(3, fixed.size)
        assertEquals(listOf("a", "b"), fixed[2].content.filterIsInstance<ContentBlock.ToolResult>().map { it.toolUseId })
        assertTrue(fixed[2].content.all { (it as ContentBlock.ToolResult).isError })
    }

    @Test
    fun `后面紧跟的是普通用户消息时，把结果放在它前面`() {
        val history = listOf(
            ChatMessage.user("hi"),
            ChatMessage(Role.ASSISTANT, listOf(toolUse("a", "tap"))),
            ChatMessage.user("继续"),
        )
        val fixed = repairDanglingToolUses(history)
        assertEquals(3, fixed.size)
        assertEquals("a", (fixed[2].content[0] as ContentBlock.ToolResult).toolUseId)
        assertEquals("继续", fixed[2].text)
    }

    @Test
    fun `只缺一部分结果时只补缺的`() {
        val history = listOf(
            ChatMessage(Role.ASSISTANT, listOf(toolUse("a", "tap"), toolUse("b", "tap"))),
            ChatMessage(Role.USER, listOf(result("a"))),
        )
        val fixed = repairDanglingToolUses(history)
        assertEquals(setOf("a", "b"), fixed[1].content.filterIsInstance<ContentBlock.ToolResult>().map { it.toolUseId }.toSet())
    }

    @Test
    fun `系统提示词包含人设语气和时间`() {
        val prompt = SystemPrompts.build(testBot(), DisplayMode.MAIN, canOperatePhone = true)
        assertTrue(prompt.contains("「小可」"))
        assertTrue(prompt.contains("你是一个爱帮忙的小助手"))
        assertTrue(prompt.contains("轻松随和"))
        assertFalse(prompt.contains("现在是"), "时间每轮都变，不能混在里面")
        assertTrue(SystemPrompts.now(0, ZoneId.of("Asia/Shanghai")).contains("1970年1月1日"))
        assertTrue(prompt.contains("主屏"))
        assertFalse(prompt.contains("后台虚拟屏"))
    }

    @Test
    fun `虚拟屏模式提示在后台操作`() {
        val prompt = SystemPrompts.build(testBot(), DisplayMode.VIRTUAL, canOperatePhone = true)
        assertTrue(prompt.contains("后台虚拟屏"))
    }

    @Test
    fun `没有手机工具时没有操作手机的段落，人设为空也不留空行标题`() {
        val bot = testBot().copy(persona = "", tone = "")
        val prompt = SystemPrompts.build(bot, DisplayMode.MAIN, canOperatePhone = false)
        assertFalse(prompt.contains("操作手机"))
        assertFalse(prompt.contains("你的人设"))
        assertFalse(prompt.contains("说话的语气"))
    }

    @Test
    fun `错误说明是中文且带细节`() {
        assertTrue(describeError(ModelException(ModelException.Kind.AUTH, "模型服务返回 401")).contains("API Key"))
        assertTrue(describeError(ModelException(ModelException.Kind.CONTEXT_TOO_LONG, "x")).contains("新建一个会话"))
        assertTrue(describeError(ModelException(ModelException.Kind.NETWORK, "断了")).contains("断了"))
        assertTrue(describeError(IllegalStateException("炸了")).contains("炸了"))
    }
}
