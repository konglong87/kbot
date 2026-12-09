package com.konglong.kbot.ui.chat.markdown

/** 行内元素。 */
sealed interface MdInline {
    data class Text(val text: String) : MdInline
    data class Code(val text: String) : MdInline
    data class Strong(val children: List<MdInline>) : MdInline
    data class Emphasis(val children: List<MdInline>) : MdInline
    data class Strike(val children: List<MdInline>) : MdInline
    data class Link(val children: List<MdInline>, val url: String) : MdInline
}

enum class MdAlign { START, CENTER, END }

/** 列表项。嵌套用 [depth] 表示（从 0 开始），[marker] 是「•」或「1.」这样的前缀。 */
data class MdListItem(val depth: Int, val marker: String, val content: List<MdInline>)

/** 块级元素。 */
sealed interface MdBlock {
    data class Heading(val level: Int, val content: List<MdInline>) : MdBlock
    data class Paragraph(val content: List<MdInline>) : MdBlock
    data class CodeBlock(val language: String, val code: String) : MdBlock
    data class Quote(val blocks: List<MdBlock>) : MdBlock
    data class ListBlock(val items: List<MdListItem>) : MdBlock
    data class Table(
        val header: List<List<MdInline>>,
        val aligns: List<MdAlign>,
        val rows: List<List<List<MdInline>>>,
    ) : MdBlock
    data object Rule : MdBlock
}
