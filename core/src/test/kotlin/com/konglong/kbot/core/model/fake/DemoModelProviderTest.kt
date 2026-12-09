package com.konglong.kbot.core.model.fake

import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.model.ModelRequest
import com.konglong.kbot.core.model.Role
import com.konglong.kbot.core.tool.ToolSpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DemoModelProviderTest {
    private val provider = DemoModelProvider()
    private val tools = listOf("read_screen", "tap", "scroll", "open_app").map { ToolSpec(it, "", JsonObject(emptyMap()), "phone") }
    private val history = mutableListOf<ChatMessage>()

    private fun next(): ContentBlock.ToolUse? = provider.decide(ModelRequest("fake", "", history, tools)).also { history += it }.toolUses.firstOrNull()

    private fun result(use: ContentBlock.ToolUse, text: String, error: Boolean = false) {
        history += ChatMessage(Role.USER, listOf(ContentBlock.ToolResult(use.id, listOf(ContentBlock.Text(text)), error)))
    }

    @Test
    fun `解析指令`() {
        val p = DemoPlan.parse("打开设置，点「显示」，把「深色主题」打开")!!
        assertEquals("com.android.settings", p.packageName)
        assertEquals(listOf("显示", "深色主题"), p.labels)
        assertEquals(true, p.switchOn)
        assertEquals(false, DemoPlan.parse("把「蓝牙」关掉")!!.switchOn)
        assertNull(DemoPlan.parse("今天天气怎么样"))
    }

    @Test
    fun `完整走一遍：打开应用、点、找不到就滚、点开关、确认`() {
        history += ChatMessage.user("打开设置，点「显示」，把「深色主题」打开")
        val open = next()!!
        assertEquals("open_app", open.name)
        result(open, "打开应用 已执行。\n\n当前屏幕：\n屏幕 1080x2400\n#3 文本 \"网络\" @1,1\n#7 行 \"显示\" @5,5")
        val tap1 = next()!!
        assertEquals("tap", tap1.name)
        assertEquals("7", tap1.input["node_id"]!!.jsonPrimitive.content)
        result(tap1, "点击 已执行。\n\n当前屏幕：\n#2 文本 \"亮度\" @1,1")
        val scroll = next()!!
        assertEquals("scroll", scroll.name)
        result(scroll, "向下滚动 已执行。\n\n当前屏幕：\n#9 开关 \"深色主题\" [关] @9,9")
        val tap2 = next()!!
        assertEquals("9", tap2.input["node_id"]!!.jsonPrimitive.content)
        result(tap2, "点击 已执行。\n\n当前屏幕：\n#9 开关 \"深色主题\" [关] @9,9")
        val verify = next()!!
        assertEquals("read_screen", verify.name)
        result(verify, "#9 开关 \"深色主题\" [开] @9,9")
        val end = provider.decide(ModelRequest("fake", "", history, tools))
        assertTrue(end.toolUses.isEmpty())
        assertTrue(end.text.contains("搞定"), end.text)
    }

    @Test
    fun `开关本来就开着就不点`() {
        history += ChatMessage.user("把「深色主题」打开")
        val read = next()!!
        assertEquals("read_screen", read.name)
        result(read, "#9 开关 \"深色主题\" [开] @9,9")
        val end = provider.decide(ModelRequest("fake", "", history, tools))
        assertTrue(end.toolUses.isEmpty())
    }
}
