package com.konglong.kbot.voice

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SpeechTextTest {
    @Test
    fun `去掉粗体斜体行内代码和删除线的记号`() {
        assertEquals("这是重点和斜体还有代码，以及旧的。", SpeechText.clean("这是**重点**和*斜体*还有`代码`，以及~~旧的~~。"))
    }

    @Test
    fun `标题引用和列表前缀去掉，行末补句号`() {
        val md = "# 今天的安排\n> 提醒一下\n- 开会\n2. 写周报\n* 买菜。"
        assertEquals("今天的安排。\n提醒一下。\n开会。\n写周报。\n买菜。", SpeechText.clean(md))
    }

    @Test
    fun `代码块整段换成一句话，连续的代码块只说一次`() {
        val md = "先这样：\n```kotlin\nval a = 1\nprintln(a)\n```\n```\nls\n```\n完成了"
        val out = SpeechText.clean(md)
        assertEquals("先这样：\n${SpeechText.CODE_PLACEHOLDER}\n完成了。", out)
        assertFalse(out.contains("println"))
    }

    @Test
    fun `没闭合的代码块之后的内容都当代码`() {
        assertEquals("开头。\n${SpeechText.CODE_PLACEHOLDER}", SpeechText.clean("开头\n```\nfoo\nbar"))
    }

    @Test
    fun `链接只念文字，裸地址念成链接，图片念描述`() {
        assertEquals("详见官网和文档。", SpeechText.clean("详见[官网](https://example.com/a?b=1)和[文档](docs/readme.md)"))
        assertEquals("打开 ${SpeechText.LINK_PLACEHOLDER} 就行。", SpeechText.clean("打开 https://example.com/x/y?z=1 就行"))
        assertEquals("截图。", SpeechText.clean("![截图](file:///a.png)"))
    }

    @Test
    fun `表格去掉分隔行，每行的单元格用逗号连起来`() {
        val md = "| 步骤 | 状态 |\n|---|:---:|\n| 打开 | 完成 |\n| 输入 | 失败 |"
        assertEquals("步骤，状态。\n打开，完成。\n输入，失败。", SpeechText.clean(md))
    }

    @Test
    fun `分隔线和空行丢掉，html 标签去掉`() {
        assertEquals("你好。\n再见。", SpeechText.clean("你好\n\n---\n<br>再见<br/>"))
    }

    @Test
    fun `表情符号去掉，普通文字保留`() {
        assertEquals("做好了。", SpeechText.clean("做好了 🎉🚀✅"))
        assertEquals("a*b 的结果是 6。", SpeechText.clean("a*b 的结果是 6"))
    }

    @Test
    fun `只剩记号的内容清理后为空`() {
        assertEquals("", SpeechText.clean("   \n---\n\n"))
        assertTrue(SpeechText.prepare("  ").isEmpty())
    }

    @Test
    fun `短文本只有一段，按句末标点合并`() {
        assertEquals(listOf("你好。我在。"), SpeechText.split("你好。我在。"))
    }

    @Test
    fun `长文按句子分段，每段不超过上限`() {
        val sentence = "这是一句比较长的话，用来测试分段的效果。"
        val text = List(30) { sentence }.joinToString("")
        val chunks = SpeechText.split(text, maxLen = 60)
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= 60 })
        assertEquals(text, chunks.joinToString(""))
        // 每段都在句末结束，没有把句子从中间切开
        assertTrue(chunks.all { it.endsWith("。") })
    }

    @Test
    fun `超长的单句先在逗号断，没有逗号再硬切`() {
        val withCommas = List(20) { "第${it}项内容" }.joinToString("，") + "。"
        val chunks = SpeechText.split(withCommas, maxLen = 30)
        assertTrue(chunks.all { it.length <= 30 })
        assertEquals(withCommas, chunks.joinToString(""))
        assertTrue(chunks.dropLast(1).all { it.endsWith("，") })

        val noCommas = "字".repeat(100)
        val hard = SpeechText.split(noCommas, maxLen = 40)
        assertEquals(listOf(40, 40, 20), hard.map { it.length })
    }

    @Test
    fun `小数点和英文缩写不会被当成句末`() {
        assertEquals(listOf("圆周率是 3.14 左右。"), SpeechText.split("圆周率是 3.14 左右。"))
        val chunks = SpeechText.split("It works. Next step.", maxLen = 12)
        assertEquals(2, chunks.size)
        assertEquals("It works. Next step.", chunks.joinToString(""))
    }

    @Test
    fun `省略号和连续标点算一个句末`() {
        val chunks = SpeechText.split("真的吗？！好吧……我去看看。", maxLen = 8)
        assertEquals("真的吗？！好吧……我去看看。", chunks.joinToString(""))
        assertTrue(chunks.none { it.startsWith("！") || it.startsWith("…") })
    }

    @Test
    fun `prepare 是清理加分段`() {
        val chunks = SpeechText.prepare("# 标题\n正文**加粗**。\n```\ncode\n```", maxLen = 20)
        assertEquals("标题。正文加粗。${SpeechText.CODE_PLACEHOLDER}", chunks.joinToString(""))
    }
}
