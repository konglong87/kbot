package com.konglong.kbot.ui.chat.markdown

/**
 * 轻量 Markdown 解析器，只覆盖聊天里常见的写法：标题、粗斜体、删除线、行内代码、代码块、
 * 列表（可嵌套）、引用、链接、表格、分隔线。未闭合的写法（流式输出到一半）按字面或尽量宽松处理，不会抛异常。
 */
object MarkdownParser {
    fun parse(source: String): List<MdBlock> = parseBlocks(source.replace("\r\n", "\n").replace('\r', '\n').split('\n'))

    fun parseInline(text: String): List<MdInline> = InlineParser(text).parse()

    // ---- 块级 ----

    private val headingRe = Regex("^ {0,3}(#{1,6})[ \\t]+(.*?)(?:[ \\t]+#+)?[ \\t]*$")
    private val ruleRe = Regex("^ {0,3}([-*_])(?:[ \\t]*\\1){2,}[ \\t]*$")
    private val listRe = Regex("^([ \\t]*)([-*+]|\\d{1,9}[.)])[ \\t]+(.*)$")
    private val tableSepRe = Regex("^[ \\t]*\\|?[ \\t]*:?-+:?[ \\t]*(\\|[ \\t]*:?-+:?[ \\t]*)*\\|?[ \\t]*$")

    private fun parseBlocks(lines: List<String>): List<MdBlock> {
        val blocks = mutableListOf<MdBlock>()
        val para = mutableListOf<String>()
        fun flushPara() {
            if (para.isNotEmpty()) {
                blocks += MdBlock.Paragraph(parseInline(para.joinToString("\n")))
                para.clear()
            }
        }

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()

            if (trimmed.isEmpty()) { flushPara(); i++; continue }

            val fence = fenceOf(trimmed)
            if (fence != null) {
                flushPara()
                val code = mutableListOf<String>()
                i++
                while (i < lines.size && !isClosingFence(lines[i].trim(), fence)) { code += lines[i]; i++ }
                if (i < lines.size) i++ // 吃掉结束围栏；没有结束围栏说明还在流式输出，按代码块处理
                blocks += MdBlock.CodeBlock(trimmed.removePrefix(fence).trim(), code.joinToString("\n"))
                continue
            }

            val heading = headingRe.find(line)
            if (heading != null) {
                flushPara()
                blocks += MdBlock.Heading(heading.groupValues[1].length, parseInline(heading.groupValues[2]))
                i++
                continue
            }

            if (ruleRe.matches(line)) { flushPara(); blocks += MdBlock.Rule; i++; continue }

            if (trimmed.startsWith(">")) {
                flushPara()
                val inner = mutableListOf<String>()
                while (i < lines.size && lines[i].trim().startsWith(">")) {
                    inner += lines[i].trim().removePrefix(">").removePrefix(" ")
                    i++
                }
                blocks += MdBlock.Quote(parseBlocks(inner))
                continue
            }

            if (line.contains('|') && i + 1 < lines.size && lines[i + 1].contains('-') && lines[i + 1].contains('|') && tableSepRe.matches(lines[i + 1])) {
                flushPara()
                val header = splitRow(line)
                val aligns = splitRow(lines[i + 1]).map(::alignOf)
                i += 2
                val rows = mutableListOf<List<List<MdInline>>>()
                while (i < lines.size && lines[i].isNotBlank() && lines[i].contains('|')) {
                    rows += normalizeRow(splitRow(lines[i]), header.size).map(::parseInline)
                    i++
                }
                blocks += MdBlock.Table(normalizeRow(header, header.size).map(::parseInline), normalizeAligns(aligns, header.size), rows)
                continue
            }

            if (listRe.matches(line)) {
                flushPara()
                i = parseList(lines, i, blocks)
                continue
            }

            para += line.trimEnd()
            i++
        }
        flushPara()
        return blocks
    }

    private fun fenceOf(trimmed: String): String? = when {
        trimmed.startsWith("```") -> "`".repeat(trimmed.takeWhile { it == '`' }.length)
        trimmed.startsWith("~~~") -> "~".repeat(trimmed.takeWhile { it == '~' }.length)
        else -> null
    }

    private fun isClosingFence(trimmed: String, fence: String) =
        trimmed.startsWith(fence) && trimmed.all { it == fence[0] }

    /** 从 [start] 开始吃一段连续的列表，返回下一行的下标。 */
    private fun parseList(lines: List<String>, start: Int, out: MutableList<MdBlock>): Int {
        val items = mutableListOf<MdListItem>()
        val indents = mutableListOf<Int>() // 当前各层缩进，递增
        var i = start
        while (i < lines.size) {
            val line = lines[i]
            val m = listRe.matchEntire(line)
            if (m == null) {
                // 缩进的延续行并进上一项；空行或别的块结束列表
                if (line.isNotBlank() && line.startsWith(" ") && items.isNotEmpty() && !fenceLike(line) && !line.trim().startsWith(">")) {
                    val last = items.removeAt(items.lastIndex)
                    items += last.copy(content = last.content + MdInline.Text("\n") + parseInline(line.trim()))
                    i++
                    continue
                }
                break
            }
            val indent = m.groupValues[1].fold(0) { acc, c -> acc + if (c == '\t') 4 else 1 }
            while (indents.isNotEmpty() && indents.last() > indent) indents.removeAt(indents.lastIndex)
            if (indents.isEmpty() || indents.last() < indent) indents += indent
            val marker = m.groupValues[2]
            items += MdListItem(
                depth = indents.size - 1,
                marker = if (marker[0].isDigit()) marker else "•",
                content = parseInline(m.groupValues[3]),
            )
            i++
        }
        out += MdBlock.ListBlock(items)
        return i
    }

    private fun fenceLike(line: String) = line.trim().let { it.startsWith("```") || it.startsWith("~~~") }

    private fun splitRow(line: String): List<String> {
        var s = line.trim()
        if (s.startsWith("|")) s = s.substring(1)
        if (s.endsWith("|") && !s.endsWith("\\|")) s = s.dropLast(1)
        val cells = mutableListOf<String>()
        val sb = StringBuilder()
        var k = 0
        while (k < s.length) {
            val c = s[k]
            if (c == '\\' && k + 1 < s.length && s[k + 1] == '|') { sb.append('|'); k += 2; continue }
            if (c == '|') { cells += sb.toString().trim(); sb.clear() } else sb.append(c)
            k++
        }
        cells += sb.toString().trim()
        return cells
    }

    private fun normalizeRow(cells: List<String>, size: Int): List<String> =
        if (cells.size >= size) cells.take(size) else cells + List(size - cells.size) { "" }

    private fun normalizeAligns(aligns: List<MdAlign>, size: Int): List<MdAlign> =
        if (aligns.size >= size) aligns.take(size) else aligns + List(size - aligns.size) { MdAlign.START }

    private fun alignOf(cell: String): MdAlign = when {
        cell.startsWith(":") && cell.endsWith(":") -> MdAlign.CENTER
        cell.endsWith(":") -> MdAlign.END
        else -> MdAlign.START
    }
}

/** 只放行常见的安全协议，其余（javascript: 等）退化成普通文字。 */
fun isSafeLinkUrl(url: String): Boolean {
    val u = url.trim().lowercase()
    return u.startsWith("http://") || u.startsWith("https://") || u.startsWith("mailto:")
}

private class InlineParser(private val s: String) {
    fun parse(): List<MdInline> = parseRange(0, s.length)

    private fun parseRange(from: Int, to: Int): List<MdInline> {
        val out = mutableListOf<MdInline>()
        val buf = StringBuilder()
        fun flush() { if (buf.isNotEmpty()) { out += MdInline.Text(buf.toString()); buf.clear() } }

        var i = from
        while (i < to) {
            val c = s[i]
            when {
                c == '\\' && i + 1 < to && s[i + 1] in ESCAPABLE -> { buf.append(s[i + 1]); i += 2 }

                c == '`' -> {
                    val run = runLength(i, '`', to)
                    val close = findBacktickClose(i + run, run, to)
                    if (close < 0) { buf.append("`".repeat(run)); i += run } else {
                        flush()
                        out += MdInline.Code(s.substring(i + run, close).let { if (it.length > 1 && it.startsWith(' ') && it.endsWith(' ')) it.substring(1, it.length - 1) else it })
                        i = close + run
                    }
                }

                c == '[' -> {
                    val link = tryLink(i, to)
                    if (link == null) { buf.append(c); i++ } else {
                        flush()
                        val (label, url, end) = link
                        val children = parseRange(label.first, label.last + 1)
                        if (isSafeLinkUrl(url)) out += MdInline.Link(children, url.trim()) else out += children
                        i = end
                    }
                }

                (c == '*' || c == '_') -> {
                    val parsed = tryEmphasis(i, to, c)
                    if (parsed == null) { buf.append(c); i++ } else { flush(); out += parsed.first; i = parsed.second }
                }

                c == '~' && s.startsWith("~~", i) -> {
                    val close = findClose(i + 2, to, "~~")
                    if (close < 0 || i + 2 >= to || s[i + 2].isWhitespace()) { buf.append("~~"); i += 2 } else {
                        flush(); out += MdInline.Strike(parseRange(i + 2, close)); i = close + 2
                    }
                }

                (c == 'h') && (s.startsWith("http://", i) || s.startsWith("https://", i)) && (i == from || !s[i - 1].isLetterOrDigit()) -> {
                    var end = i
                    while (end < to && !s[end].isWhitespace() && s[end] != '<' && s[end] != '>') end++
                    while (end > i && s[end - 1] in TRAILING_PUNCT) end--
                    flush()
                    val url = s.substring(i, end)
                    out += MdInline.Link(listOf(MdInline.Text(url)), url)
                    i = end
                }

                else -> { buf.append(c); i++ }
            }
        }
        flush()
        return out
    }

    private fun runLength(at: Int, ch: Char, to: Int): Int {
        var n = 0
        while (at + n < to && s[at + n] == ch) n++
        return n
    }

    private fun findBacktickClose(from: Int, run: Int, to: Int): Int {
        var j = from
        while (j < to) {
            if (s[j] == '`') {
                val n = runLength(j, '`', to)
                if (n == run) return j
                j += n
            } else j++
        }
        return -1
    }

    /** 找 [delim] 的收尾位置：前面不能是空白，内容不能为空。找不到返回 -1。 */
    private fun findClose(from: Int, to: Int, delim: String): Int {
        var j = from
        while (j < to) {
            if (s[j] == '\\') { j += 2; continue }
            if (s[j] == '`') { // 跳过行内代码，免得代码里的星号被当成收尾
                val n = runLength(j, '`', to)
                val close = findBacktickClose(j + n, n, to)
                j = if (close < 0) j + n else close + n
                continue
            }
            if (s.startsWith(delim, j) && j > from && !s[j - 1].isWhitespace()) return j
            j++
        }
        return -1
    }

    private fun tryEmphasis(i: Int, to: Int, ch: Char): Pair<MdInline, Int>? {
        // 单词中间的下划线（snake_case）不算强调
        if (ch == '_' && i > 0 && s[i - 1].isLetterOrDigit()) return null
        val run = runLength(i, ch, to)
        if (run > 3) return null
        val delim = ch.toString().repeat(run)
        val contentStart = i + run
        if (contentStart >= to || s[contentStart].isWhitespace()) return null
        val close = findCloseExact(contentStart, to, ch, run)
        if (close < 0) return null
        if (ch == '_' && close + run < to && s[close + run].isLetterOrDigit()) return null
        val children = parseRange(contentStart, close)
        val node = when (run) {
            1 -> MdInline.Emphasis(children)
            2 -> MdInline.Strong(children)
            else -> MdInline.Strong(listOf(MdInline.Emphasis(children)))
        }
        return node to close + delim.length
    }

    /** 找长度恰好为 [run] 的 [ch] 连续串作为收尾。 */
    private fun findCloseExact(from: Int, to: Int, ch: Char, run: Int): Int {
        var j = from
        while (j < to) {
            val c = s[j]
            if (c == '\\') { j += 2; continue }
            if (c == '`') {
                val n = runLength(j, '`', to)
                val close = findBacktickClose(j + n, n, to)
                j = if (close < 0) j + n else close + n
                continue
            }
            if (c == ch) {
                val n = runLength(j, ch, to)
                if (j > from && !s[j - 1].isWhitespace() && (n == run || (run == 2 && n == 3))) {
                    // 「**粗体 *斜体***」这种，三个星号里后两个收粗体
                    return j + (n - run)
                }
                j += n
            } else j++
        }
        return -1
    }

    private data class LinkParts(val label: IntRange, val url: String, val end: Int)

    private fun tryLink(i: Int, to: Int): LinkParts? {
        var depth = 0
        var j = i
        while (j < to) {
            when (s[j]) {
                '\\' -> j++
                '[' -> depth++
                ']' -> { depth--; if (depth == 0) break }
            }
            j++
        }
        if (j >= to || s[j] != ']' || j + 1 >= to || s[j + 1] != '(') return null
        var k = j + 2
        var paren = 1
        while (k < to) {
            when (s[k]) {
                '(' -> paren++
                ')' -> { paren--; if (paren == 0) break }
                '\n' -> return null
            }
            k++
        }
        if (k >= to) return null
        val rawUrl = s.substring(j + 2, k).trim().substringBefore(' ') // 丢掉可选的标题
        if (rawUrl.isEmpty()) return null
        return LinkParts((i + 1)..(j - 1), rawUrl.removeSurrounding("<", ">"), k + 1)
    }

    private companion object {
        const val ESCAPABLE = "\\`*_{}[]()#+-.!|~>"
        const val TRAILING_PUNCT = ".,;:!?)）。，；：！？、\"'"
    }
}
