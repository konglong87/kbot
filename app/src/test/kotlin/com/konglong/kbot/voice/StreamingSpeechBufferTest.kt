package com.konglong.kbot.voice

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StreamingSpeechBufferTest {
    @Test
    fun `增量标点到达后立即输出完整句子`() {
        val buffer = StreamingSpeechBuffer()
        assertTrue(buffer.append("你好").isEmpty())
        assertTrue(buffer.append("，世界").isEmpty())
        assertEquals(listOf("你好，世界。"), buffer.append("。"))
    }

    @Test
    fun `标点可以跨越多个增量`() {
        val buffer = StreamingSpeechBuffer()
        buffer.append("第一句")
        assertEquals(listOf("第一句。"), buffer.append("。第二"))
        assertEquals(listOf("第二句。"), buffer.append("句。"))
    }

    @Test
    fun `英文小数点不会误切`() {
        val buffer = StreamingSpeechBuffer()
        assertTrue(buffer.append("版本 3.").isEmpty())
        assertTrue(buffer.append("14 很稳定").isEmpty())
        assertEquals(listOf("版本 3.14 很稳定。"), buffer.flush())
    }

    @Test
    fun `markdown在输出前清理`() {
        val buffer = StreamingSpeechBuffer()
        assertEquals(listOf("标题。"), buffer.append("# 标题。"))
    }

    @Test
    fun `flush会输出没有句末标点的剩余文本`() {
        val buffer = StreamingSpeechBuffer()
        buffer.append("还没有结束")
        assertEquals(listOf("还没有结束。"), buffer.flush())
    }

    @Test
    fun `超长文本优先在逗号附近切分`() {
        val buffer = StreamingSpeechBuffer(limit = 16)
        val output = buffer.append("第一段内容，第二段内容，第三段内容，") + buffer.flush()
        assertTrue(output.size >= 2)
        assertTrue(output.all { it.length <= 20 })
    }

    @Test
    fun `clear会丢弃未完成文本`() {
        val buffer = StreamingSpeechBuffer()
        buffer.append("未完成")
        buffer.clear()
        assertTrue(buffer.flush().isEmpty())
    }

    @Test fun `代码跨越多个分片时不念代码内容`() {
        val buffer = StreamingSpeechBuffer()
        assertEquals(listOf(SpeechText.CODE_PLACEHOLDER), buffer.append("```kt\nsecret。"))
        assertEquals(listOf("下一句。"), buffer.append("more\n```\n下一句。"))
    }
}
