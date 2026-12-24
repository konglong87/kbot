package com.konglong.kbot.core.agent

import com.konglong.kbot.core.confirm.ConfirmationGate
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.model.ModelException
import com.konglong.kbot.core.model.Role
import com.konglong.kbot.core.screen.ScreenController
import com.konglong.kbot.core.testsupport.FakeTool
import com.konglong.kbot.core.testsupport.FunctionProvider
import com.konglong.kbot.core.testsupport.failWith
import com.konglong.kbot.core.testsupport.reply
import com.konglong.kbot.core.testsupport.scriptedProvider
import com.konglong.kbot.core.testsupport.testBot
import com.konglong.kbot.core.testsupport.toolUse
import com.konglong.kbot.core.tool.ToolContext
import com.konglong.kbot.core.tool.ToolRegistry
import com.konglong.kbot.core.tool.ToolResult
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ContextTrimmerTest {
    /** 一超过就压，不攒。下面大部分用例只关心压成什么样，不关心什么时候压。 */
    private val now = ContextTrimPolicy().tight()

    private fun screen(n: Int, lines: Int = 30) = buildString {
        append("屏幕 1080x2400，应用 com.example.app$n，共 $lines 个有效控件")
        for (i in 1..lines) append("\n#$i 按钮 \"第 $n 屏的按钮 $i\" @100,${i * 10}")
    }

    private fun image(n: Int) = ContentBlock.Image("image/jpeg", "base64-of-shot-$n")

    /** 一轮「助手调工具 → 工具结果」。 */
    private fun round(id: String, result: List<ContentBlock>, text: String = "我来操作一下") = listOf(
        ChatMessage(Role.ASSISTANT, listOf(ContentBlock.Text(text), ContentBlock.ToolUse(id, "read_screen", kotlinx.serialization.json.JsonObject(emptyMap())))),
        ChatMessage(Role.USER, listOf(ContentBlock.ToolResult(id, result))),
    )

    private fun history(screens: Int, withImages: Boolean = false): List<ChatMessage> = buildList {
        add(ChatMessage.user("帮我设置闹钟"))
        for (n in 1..screens) {
            val content = buildList<ContentBlock> {
                add(ContentBlock.Text(screen(n)))
                if (withImages) add(image(n))
            }
            addAll(round("t$n", content))
        }
    }

    private fun resultTexts(messages: List<ChatMessage>) = messages.flatMap { it.content }
        .filterIsInstance<ContentBlock.ToolResult>()
        .map { r -> r.content.filterIsInstance<ContentBlock.Text>().joinToString("") { it.text } }

    private fun images(messages: List<ChatMessage>) = messages.flatMap { it.content }
        .filterIsInstance<ContentBlock.ToolResult>()
        .flatMap { it.content }
        .filterIsInstance<ContentBlock.Image>()

    @Test
    fun `整屏文字只保留最近两份，更早的压成一行并留下屏幕概况`() {
        val trimmed = ContextTrimmer.trim(history(5), now)
        val texts = resultTexts(trimmed)
        assertEquals(5, texts.size)
        for (i in 0..2) {
            assertTrue(texts[i].startsWith("（较早的屏幕内容已省略"), texts[i])
            assertTrue(texts[i].contains("应用 com.example.app${i + 1}，共 30 个有效控件"))
            assertFalse(texts[i].contains("按钮"))
        }
        assertEquals(screen(4), texts[3])
        assertEquals(screen(5), texts[4])
    }

    @Test
    fun `动作结果里附带的当前屏幕也压缩，前面的操作说明保留`() {
        val action = { n: Int -> "点击「设置」 已执行。\n\n当前屏幕：\n${screen(n)}" }
        val messages = buildList {
            add(ChatMessage.user("开始"))
            for (n in 1..4) addAll(round("a$n", listOf(ContentBlock.Text(action(n)))))
        }
        val texts = resultTexts(ContextTrimmer.trim(messages, now))
        assertTrue(texts[0].startsWith("点击「设置」 已执行。\n\n当前屏幕：\n（较早的屏幕内容已省略"))
        assertFalse(texts[1].contains("按钮"))
        assertEquals(action(3), texts[2])
        assertEquals(action(4), texts[3])
    }

    @Test
    fun `截图只保留最近两张，更早的换成一句话，同一条结果里的文字说明保留`() {
        val messages = buildList {
            add(ChatMessage.user("看看"))
            for (n in 1..4) addAll(round("s$n", listOf(ContentBlock.Text("截屏，尺寸 1080x2400。"), image(n))))
        }
        val trimmed = ContextTrimmer.trim(messages, now)
        assertEquals(listOf("base64-of-shot-3", "base64-of-shot-4"), images(trimmed).map { it.base64 })
        val texts = resultTexts(trimmed)
        assertEquals("截屏，尺寸 1080x2400。${ContextTrimmer.IMAGE_OMITTED}", texts[0])
        assertEquals("截屏，尺寸 1080x2400。${ContextTrimmer.IMAGE_OMITTED}", texts[1])
        assertEquals("截屏，尺寸 1080x2400。", texts[3])
    }

    @Test
    fun `名额按图片和整屏文字各算各的`() {
        val trimmed = ContextTrimmer.trim(history(4, withImages = true), now)
        assertEquals(2, images(trimmed).size)
        assertEquals(2, resultTexts(trimmed).count { it.contains("按钮") })
    }

    @Test
    fun `工具调用和结果仍然一一对应，消息条数和角色不变，调用本身不动`() {
        val original = history(6, withImages = true)
        val trimmed = ContextTrimmer.trim(original, now)
        assertEquals(original.size, trimmed.size)
        assertEquals(original.map { it.role }, trimmed.map { it.role })
        val callIds = trimmed.flatMap { it.toolUses }.map { it.id }
        val resultIds = trimmed.flatMap { it.content }.filterIsInstance<ContentBlock.ToolResult>().map { it.toolUseId }
        assertEquals(callIds, resultIds)
        assertEquals(original.flatMap { it.toolUses }, trimmed.flatMap { it.toolUses })
        // 助手文字、用户原话原样保留
        assertEquals(original.filter { it.role == Role.ASSISTANT }, trimmed.filter { it.role == Role.ASSISTANT })
        assertEquals(original.first(), trimmed.first())
        // 每个结果都还有内容（不能出现空结果）
        assertTrue(trimmed.flatMap { it.content }.filterIsInstance<ContentBlock.ToolResult>().all { it.content.isNotEmpty() })
    }

    @Test
    fun `一条消息里多个并行工具结果也逐个处理，错误标记保留`() {
        val messages = listOf(
            ChatMessage.user("x"),
            ChatMessage(Role.ASSISTANT, listOf(ContentBlock.ToolUse("a", "t", kotlinx.serialization.json.JsonObject(emptyMap())), ContentBlock.ToolUse("b", "t", kotlinx.serialization.json.JsonObject(emptyMap())))),
            ChatMessage(Role.USER, listOf(ContentBlock.ToolResult("a", listOf(ContentBlock.Text(screen(1)))), ContentBlock.ToolResult("b", listOf(ContentBlock.Text("失败"), image(1)), isError = true))),
        ) + history(3).drop(1)
        val trimmed = ContextTrimmer.trim(messages, now.copy(keepImages = 0, keepScreens = 1))
        val results = trimmed[2].content.filterIsInstance<ContentBlock.ToolResult>()
        assertEquals(listOf("a", "b"), results.map { it.toolUseId })
        assertTrue(results[1].isError)
        assertEquals(listOf(ContentBlock.Text("失败"), ContentBlock.Text(ContextTrimmer.IMAGE_OMITTED)), results[1].content)
    }

    @Test
    fun `用户自己发的图片和文字不动，只裁工具结果`() {
        val userImage = ChatMessage(Role.USER, listOf(ContentBlock.Text("看这张图"), image(99)))
        val messages = listOf(userImage) + history(5, withImages = true).drop(1)
        val trimmed = ContextTrimmer.trim(messages, now)
        assertEquals(userImage, trimmed[0])
    }

    @Test
    fun `正文很短的读屏结果不压`() {
        val short = "屏幕 1080x2400，应用 com.x，共 2 个有效控件\n#1 按钮 \"确定\" @1,1\n#2 按钮 \"取消\" @2,2"
        val messages = listOf(ChatMessage.user("x")) + (1..4).flatMap { round("t$it", listOf(ContentBlock.Text(short))) }
        val trimmed = ContextTrimmer.trim(messages, now)
        assertEquals(messages, trimmed)
    }

    @Test
    fun `没有要裁的东西时原样返回同一个列表，空列表也行`() {
        val h = history(2)
        assertSame(h, ContextTrimmer.trim(h, now))
        assertEquals(emptyList(), ContextTrimmer.trim(emptyList()))
    }

    @Test
    fun `不修改传进来的列表和消息，裁两次和裁一次结果一样`() {
        val original = history(6, withImages = true)
        val snapshot = original.toList()
        val once = ContextTrimmer.trim(original, now)
        assertEquals(snapshot, original)
        assertEquals(once, ContextTrimmer.trim(once, now))
    }

    @Test
    fun `名额设成零就全部压缩`() {
        val trimmed = ContextTrimmer.trim(history(3, withImages = true), now.copy(keepImages = 0, keepScreens = 0))
        assertEquals(0, images(trimmed).size)
        assertTrue(resultTexts(trimmed).none { it.contains("按钮") })
    }

    @Test
    fun `攒够一批才压，两次压缩之间前面的内容一个字都不变`() {
        fun full(n: Int) = resultTexts(ContextTrimmer.trim(history(n))).count { it.contains("按钮") }
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 2, 3, 4, 5, 6, 2), (1..12).map(::full))
        for (n in 1..20) {
            val before = ContextTrimmer.trim(history(n))
            val after = ContextTrimmer.trim(history(n + 1))
            if (full(n + 1) > full(n)) assertEquals(before, after.take(before.size), "第 $n 屏")
        }
    }

    // ---- 接到智能体循环里 ----

    private val ctx = object : ToolContext {
        override val sessionId = "s1"
        override val botId = "b1"
        override val confirmations = ConfirmationGate { error("不该问确认") }
        override suspend fun screen(): ScreenController = error("不该读屏")
    }

    private class Recorder : AgentListener {
        val messages = mutableListOf<ChatMessage>()
        override suspend fun onMessage(message: ChatMessage) { messages += message }
    }

    @Test
    fun `循环里发给模型的历史被裁剪，交给调用方落库的消息保持完整`() = runTest {
        var n = 0
        val tool = FakeTool("read_screen") { _, _ -> n++; ToolResult(listOf(ContentBlock.Text(screen(n)), image(n))) }
        val provider = scriptedProvider(
            *(1..5).map { reply("看一眼", listOf(toolUse("t$it", "read_screen"))) }.toTypedArray(),
            reply("做完了"),
        )
        val rec = Recorder()
        val outcome = DefaultAgentRunner(sleep = {}, trimPolicy = now).run(
            provider,
            AgentRunInput("s1", testBot(), "m", "系统", listOf(ChatMessage.user("开始")), ToolRegistry(listOf(tool)), ctx, AgentLimits(maxStepsWithoutProgress = 0)),
            rec,
        )
        assertEquals(AgentOutcome.Finished, outcome)

        // 最后一次请求：历史里有 5 个结果，只有最近 2 张图、2 份整屏文字是完整的
        val last = provider.requests.last().messages
        assertEquals(listOf("base64-of-shot-4", "base64-of-shot-5"), images(last).map { it.base64 })
        assertEquals(2, resultTexts(last).count { it.contains("按钮") })
        // 请求里调用和结果仍然成对
        assertEquals(last.flatMap { it.toolUses }.map { it.id }, last.flatMap { it.content }.filterIsInstance<ContentBlock.ToolResult>().map { it.toolUseId })

        // 落库的是完整内容：5 张图、5 份整屏文字
        assertEquals(5, images(rec.messages).size)
        assertEquals(5, resultTexts(rec.messages).count { it.contains("按钮") })
    }

    @Test
    fun `自定义裁剪名额生效`() = runTest {
        var n = 0
        val tool = FakeTool("read_screen") { _, _ -> n++; ToolResult(listOf(image(n))) }
        val provider = scriptedProvider(
            *(1..4).map { reply("", listOf(toolUse("t$it", "read_screen"))) }.toTypedArray(),
            reply("好了"),
        )
        DefaultAgentRunner(sleep = {}, trimPolicy = now.copy(keepImages = 1)).run(
            provider,
            AgentRunInput("s1", testBot(), "m", "系统", listOf(ChatMessage.user("开始")), ToolRegistry(listOf(tool)), ctx, AgentLimits(maxStepsWithoutProgress = 0)),
            Recorder(),
        )
        assertEquals(listOf("base64-of-shot-4"), images(provider.requests.last().messages).map { it.base64 })
    }

    @Test
    fun `上下文放不下时压紧再试一次，之后也一直压紧`() = runTest {
        var n = 0
        val tool = FakeTool("read_screen") { _, _ -> n++; ToolResult(listOf(ContentBlock.Text(screen(n)))) }
        val sizes = mutableListOf<Int>()
        val provider = FunctionProvider { request ->
            val full = resultTexts(request.messages).count { it.contains("按钮") }
            sizes += full
            when {
                full > 3 -> failWith(ModelException.Kind.CONTEXT_TOO_LONG)
                n < 6 -> reply("", listOf(toolUse("t$n", "read_screen")))
                else -> reply("好了")
            }
        }
        val outcome = DefaultAgentRunner(sleep = {}).run(
            provider,
            AgentRunInput("s1", testBot(), "m", "系统", listOf(ChatMessage.user("开始")), ToolRegistry(listOf(tool)), ctx, AgentLimits(maxStepsWithoutProgress = 0)),
            Recorder(),
        )
        assertEquals(AgentOutcome.Finished, outcome)
        assertEquals(listOf(0, 1, 2, 3, 4, 2, 2, 2), sizes)
    }
}
