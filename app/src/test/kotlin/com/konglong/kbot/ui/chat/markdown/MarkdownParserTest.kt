package com.konglong.kbot.ui.chat.markdown

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class MarkdownParserTest {
    private fun blocks(s: String) = MarkdownParser.parse(s)
    private fun inline(s: String) = MarkdownParser.parseInline(s)
    private fun t(s: String) = MdInline.Text(s)

    @Test
    fun `标题按级别解析，去掉尾部井号`() {
        assertEquals(
            listOf(MdBlock.Heading(1, listOf(t("大标题"))), MdBlock.Heading(3, listOf(t("小标题")))),
            blocks("# 大标题\n### 小标题 ###"),
        )
    }

    @Test
    fun `井号后没有空格不是标题`() {
        assertEquals(listOf(MdBlock.Paragraph(listOf(t("#没空格")))), blocks("#没空格"))
    }

    @Test
    fun `粗体斜体删除线行内代码`() {
        assertEquals(
            listOf(t("a "), MdInline.Strong(listOf(t("粗"))), t(" "), MdInline.Emphasis(listOf(t("斜"))), t(" "),
                MdInline.Strike(listOf(t("删"))), t(" "), MdInline.Code("code")),
            inline("a **粗** *斜* ~~删~~ `code`"),
        )
    }

    @Test
    fun `三个星号是粗斜体，嵌套粗体里有斜体`() {
        assertEquals(listOf(MdInline.Strong(listOf(MdInline.Emphasis(listOf(t("x")))))), inline("***x***"))
        assertEquals(
            listOf(MdInline.Strong(listOf(t("粗 "), MdInline.Emphasis(listOf(t("斜")))))),
            inline("**粗 *斜***"),
        )
    }

    @Test
    fun `下划线粗斜体可用，单词中间的下划线不算`() {
        assertEquals(listOf(MdInline.Strong(listOf(t("b")))), inline("__b__"))
        assertEquals(listOf(t("snake_case_name")), inline("snake_case_name"))
    }

    @Test
    fun `星号两边有空格是字面星号`() {
        assertEquals(listOf(t("2 * 3 * 4")), inline("2 * 3 * 4"))
    }

    @Test
    fun `行内代码里的符号不再解析`() {
        assertEquals(listOf(MdInline.Code("**x**")), inline("`**x**`"))
        assertEquals(listOf(MdInline.Code("a`b")), inline("``a`b``"))
    }

    @Test
    fun `未闭合的符号按字面输出`() {
        assertEquals(listOf(t("**还没写完")), inline("**还没写完"))
        assertEquals(listOf(t("`半截")), inline("`半截"))
        assertEquals(listOf(t("[文字](目标")), inline("[文字](目标"))
    }

    @Test
    fun `反斜杠转义`() {
        assertEquals(listOf(t("*不是斜体*")), inline("\\*不是斜体\\*"))
    }

    @Test
    fun `链接，带格式的文字`() {
        assertEquals(
            listOf(t("看 "), MdInline.Link(listOf(MdInline.Strong(listOf(t("这里")))), "https://example.com/a?b=1")),
            inline("看 [**这里**](https://example.com/a?b=1)"),
        )
    }

    @Test
    fun `不安全的链接协议退化成文字`() {
        assertEquals(listOf(t("点我")), inline("[点我](javascript:alert(1))"))
    }

    @Test
    fun `裸网址自动成链接，句尾标点不算进去`() {
        assertEquals(
            listOf(t("见 "), MdInline.Link(listOf(t("https://a.com/x")), "https://a.com/x"), t("。")),
            inline("见 https://a.com/x。"),
        )
    }

    @Test
    fun `代码块保留原样，语言取围栏后的词`() {
        val b = blocks("前\n```kotlin\nval a = **1**\n\n  indent\n```\n后")
        assertEquals(3, b.size)
        assertEquals(MdBlock.CodeBlock("kotlin", "val a = **1**\n\n  indent"), b[1])
    }

    @Test
    fun `没闭合的代码块（流式中）也按代码块`() {
        assertEquals(listOf(MdBlock.CodeBlock("", "半截代码\n还有")), blocks("```\n半截代码\n还有"))
    }

    @Test
    fun `无序列表和有序列表`() {
        val list = assertIs<MdBlock.ListBlock>(blocks("- 一\n* 二\n+ 三").single())
        assertEquals(listOf("•", "•", "•"), list.items.map { it.marker })
        assertEquals(listOf(t("二")), list.items[1].content)

        val ordered = assertIs<MdBlock.ListBlock>(blocks("1. 甲\n2. 乙").single())
        assertEquals(listOf("1.", "2."), ordered.items.map { it.marker })
    }

    @Test
    fun `嵌套列表按缩进算层级`() {
        val list = assertIs<MdBlock.ListBlock>(blocks("- a\n  - b\n    - c\n- d").single())
        assertEquals(listOf(0, 1, 2, 0), list.items.map { it.depth })
    }

    @Test
    fun `列表项的缩进续行并进上一项`() {
        val list = assertIs<MdBlock.ListBlock>(blocks("- 第一行\n  接着写\n- 第二项").single())
        assertEquals(2, list.items.size)
        assertEquals(listOf(t("第一行"), t("\n"), t("接着写")), list.items[0].content)
    }

    @Test
    fun `开头的粗体不是列表`() {
        assertIs<MdBlock.Paragraph>(blocks("**粗体** 开头").single())
    }

    @Test
    fun `引用块可含其他块`() {
        val q = assertIs<MdBlock.Quote>(blocks("> # 标题\n> 正文\n> - 项").single())
        assertEquals(3, q.blocks.size)
        assertIs<MdBlock.Heading>(q.blocks[0])
        assertIs<MdBlock.ListBlock>(q.blocks[2])
    }

    @Test
    fun `表格：表头、对齐、行，缺的格子补空`() {
        val table = assertIs<MdBlock.Table>(blocks("| 名 | 值 | 备注 |\n|:--|:-:|--:|\n| a | 1 |\n| b | 2 | **x** |").single())
        assertEquals(listOf(listOf(t("名")), listOf(t("值")), listOf(t("备注"))), table.header)
        assertEquals(listOf(MdAlign.START, MdAlign.CENTER, MdAlign.END), table.aligns)
        assertEquals(2, table.rows.size)
        assertEquals(emptyList(), table.rows[0][2])
        assertEquals(listOf(MdInline.Strong(listOf(t("x")))), table.rows[1][2])
    }

    @Test
    fun `没有分隔行的竖线不是表格`() {
        assertIs<MdBlock.Paragraph>(blocks("a | b\nc | d").single())
    }

    @Test
    fun `分隔线`() {
        assertEquals(listOf(MdBlock.Rule, MdBlock.Rule), blocks("---\n\n* * *"))
    }

    @Test
    fun `段落里的换行保留，空行分段`() {
        val b = blocks("第一行\n第二行\n\n另一段")
        assertEquals(2, b.size)
        assertEquals(listOf(t("第一行\n第二行")), (b[0] as MdBlock.Paragraph).content)
    }

    @Test
    fun `空串和乱七八糟的输入不抛异常`() {
        assertTrue(blocks("").isEmpty())
        for (s in listOf("|", "||\n||", "[", "[]()", "**", "```", ">", "-", "1.", "~~", "`", "\\", "[a](", "# ")) {
            blocks(s)
        }
    }
}
