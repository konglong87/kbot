package com.konglong.kbot.voice

import kotlin.test.Test
import kotlin.test.assertEquals

class ConfirmReplyParserTest {
    private fun parse(s: String?) = ConfirmReplyParser.parse(s)

    @Test
    fun `明确同意`() {
        listOf("同意", "同意。", "好的", "可以", "没问题", "确认执行", "是的", "OK", "yes", "嗯，好").forEach {
            assertEquals(ConfirmReply.APPROVE, parse(it), it)
        }
    }

    @Test
    fun `明确拒绝`() {
        listOf("拒绝", "不同意", "不行", "不要发", "别发", "取消", "算了吧", "no", "不好", "不可以").forEach {
            assertEquals(ConfirmReply.DENY, parse(it), it)
        }
    }

    @Test
    fun `同时出现同意和否定词时按拒绝算`() {
        assertEquals(ConfirmReply.DENY, parse("同意不了"))
        assertEquals(ConfirmReply.DENY, parse("好的，不过先别发"))
    }

    @Test
    fun `太长的话即使带了同意的字也不算同意`() {
        assertEquals(ConfirmReply.UNCLEAR, parse("你说的这个操作我想了想还是先看看再说吧可以吗你觉得呢"))
    }

    @Test
    fun `口头禅和夹在别的话里的好不算同意`() {
        assertEquals(ConfirmReply.UNCLEAR, parse("嗯"))
        assertEquals(ConfirmReply.UNCLEAR, parse("你好"))
        assertEquals(ConfirmReply.UNCLEAR, parse("嗯啊哈"))
        assertEquals(ConfirmReply.UNCLEAR, parse("还行吧再看看"))
    }

    @Test
    fun `听不清和空`() {
        assertEquals(ConfirmReply.UNCLEAR, parse(null))
        assertEquals(ConfirmReply.UNCLEAR, parse("  。 "))
        assertEquals(ConfirmReply.UNCLEAR, parse("今天天气"))
    }

    @Test
    fun `英文只认完整的词，书和 know 不算`() {
        assertEquals(ConfirmReply.UNCLEAR, parse("book"))
        assertEquals(ConfirmReply.UNCLEAR, parse("know"))
    }
}
