package com.konglong.kbot.voice

/**
 * 把模型回复里的 Markdown 变成适合念的文字，并切成一段一段交给朗读引擎。
 * 纯函数，不依赖 Android。
 */
object SpeechText {
    const val CODE_PLACEHOLDER = "这里有一段代码，我就不念了。"
    const val LINK_PLACEHOLDER = "链接"

    /** 一段朗读的字数上限：太长的段落引擎会卡顿，也没法中途打断。 */
    const val DEFAULT_CHUNK = 120

    internal val fence = Regex("^\\s*(```|~~~)")
    private val tableRule = Regex("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$")
    private val horizontalRule = Regex("^\\s*([-*_])(\\s*\\1){2,}\\s*$")
    private val heading = Regex("^\\s{0,3}#{1,6}\\s+")
    private val quote = Regex("^\\s*(>\\s?)+")
    private val bullet = Regex("^\\s*([-*+•]|\\d{1,3}[.)、])\\s+")
    private val image = Regex("!\\[([^\\]]*)]\\([^)]*\\)")
    private val link = Regex("\\[([^\\]]+)]\\([^)]*\\)")
    private val bareUrl = Regex("(https?://|www\\.)[^\\s，。！？；、）)]+")
    private val htmlTag = Regex("</?[a-zA-Z][^>]*>")
    private val inlineCode = Regex("`+([^`]+)`+")
    private val bold = Regex("(\\*\\*|__)(.+?)\\1")
    private val italic = Regex("(?<![\\w*])[*_]([^*_\\s][^*_]*?)[*_](?![\\w*])")
    private val strike = Regex("~~(.+?)~~")
    private val spaces = Regex("[ \\t\\u00A0]+")

    internal const val END_MARKS = "。！？!?；;…"
    internal const val SOFT_MARKS = "，,、：:"

    /** 清理后的文字，每个原始行一行；清理完什么都不剩时返回空串。 */
    fun clean(markdown: String): String {
        val out = ArrayList<String>()
        var inFence = false
        for (raw in markdown.replace("\r\n", "\n").lines()) {
            if (fence.containsMatchIn(raw)) {
                if (!inFence) out += CODE_PLACEHOLDER
                inFence = !inFence
                continue
            }
            if (inFence) continue
            if (raw.isBlank() || horizontalRule.matches(raw) || tableRule.matches(raw)) continue
            var line = raw
            line = if (line.trimStart().startsWith("|")) tableRow(line) else line
            line = line.replace(heading, "").replace(quote, "").replace(bullet, "")
            line = inline(line).trim()
            if (line.isBlank()) continue
            out += finishSentence(line)
        }
        return collapseRepeats(out).joinToString("\n")
    }

    private fun tableRow(line: String): String =
        line.trim().trim('|').split('|').map { it.trim() }.filter { it.isNotEmpty() }.joinToString("，")

    private fun inline(text: String): String {
        var s = text
        s = s.replace(image) { it.groupValues[1] }
        s = s.replace(link) { it.groupValues[1] }
        s = s.replace(bareUrl, LINK_PLACEHOLDER)
        s = s.replace(htmlTag, "")
        s = s.replace(inlineCode) { it.groupValues[1] }
        s = s.replace(bold) { it.groupValues[2] }
        s = s.replace(strike) { it.groupValues[1] }
        s = s.replace(italic) { it.groupValues[1] }
        s = stripEmoji(s)
        return s.replace(spaces, " ")
    }

    /** 表情符号念出来是「笑脸」「火箭」之类的描述，听着很怪，直接去掉。 */
    private fun stripEmoji(s: String): String {
        if (s.none { it.code >= 0x2600 || it == '‍' }) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            i += Character.charCount(cp)
            val emoji = cp in 0x1F000..0x1FAFF || cp in 0x2600..0x27BF || cp == 0xFE0F || cp == 0x200D || cp in 0x2B00..0x2BFF
            if (!emoji) sb.appendCodePoint(cp)
        }
        return sb.toString()
    }

    private fun finishSentence(line: String): String =
        if (line.last() in END_MARKS || line.last() in ".：:”\"」)）") line else "$line。"

    /** 连着出现的「代码略」只留一个。 */
    private fun collapseRepeats(lines: List<String>): List<String> {
        val out = ArrayList<String>(lines.size)
        for (l in lines) if (!(l == CODE_PLACEHOLDER && out.lastOrNull() == l)) out += l
        return out
    }

    /** 切成每段不超过 [maxLen] 个字的朗读段，优先在句末断，其次在逗号断，实在没有才硬切。 */
    fun split(text: String, maxLen: Int = DEFAULT_CHUNK): List<String> {
        require(maxLen >= 8) { "maxLen 太小" }
        val sentences = ArrayList<String>()
        for (line in text.lines()) {
            val t = line.trim()
            if (t.isNotEmpty()) sentences += sentencesOf(t)
        }
        val chunks = ArrayList<String>()
        val cur = StringBuilder()
        for (s in sentences.flatMap { fit(it, maxLen) }) {
            if (cur.isNotEmpty() && cur.length + s.length > maxLen) {
                chunks += cur.toString()
                cur.setLength(0)
            }
            cur.append(s)
        }
        if (cur.isNotEmpty()) chunks += cur.toString()
        return chunks
    }

    /** 清理加分段。 */
    fun prepare(markdown: String, maxLen: Int = DEFAULT_CHUNK): List<String> = split(clean(markdown), maxLen)

    /** 在句末标点后断开；英文句号只有后面跟空格或结尾才算句末（避免切坏 3.14）。 */
    private fun sentencesOf(line: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        for ((i, c) in line.withIndex()) {
            sb.append(c)
            val next = line.getOrNull(i + 1)
            val end = c in END_MARKS || (c == '.' && (next == null || next == ' '))
            if (end && (next == null || next !in END_MARKS)) {
                out += sb.toString()
                sb.setLength(0)
            }
        }
        if (sb.isNotBlank()) out += sb.toString()
        return out
    }

    /** 单个句子超长时，先在逗号处断，再硬切。 */
    private fun fit(sentence: String, maxLen: Int): List<String> {
        if (sentence.length <= maxLen) return listOf(sentence)
        val pieces = ArrayList<String>()
        val sb = StringBuilder()
        for (c in sentence) {
            sb.append(c)
            if (c in SOFT_MARKS && sb.length >= maxLen / 2) {
                pieces += sb.toString()
                sb.setLength(0)
            }
        }
        if (sb.isNotEmpty()) pieces += sb.toString()
        return pieces.flatMap { it.chunked(maxLen) }
    }
}
