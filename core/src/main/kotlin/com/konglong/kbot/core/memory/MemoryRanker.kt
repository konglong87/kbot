package com.konglong.kbot.core.memory

import kotlin.math.sqrt

/**
 * 记忆的文本处理：切词、相似度。不依赖任何分词库——中文按相邻两字切（单字落单时取单字），
 * 英文和数字按连续字母数字切成词。
 */
object MemoryText {
    /** 出现在两字组边缘就会把它丢掉的虚字，免得「我喜」「在杭」这类碎片到处命中。 */
    private const val FILLER_CHARS = "的了是我你他她它们吗呢吧啊呀嘛在有和也就都很把被给跟与及并或而且但"

    /** 几乎每条记忆都有、没有区分度的词。 */
    private val FILLER_TOKENS = setOf("用户", "the", "and", "for", "that", "this", "with", "you", "are", "was", "has", "his", "her")

    private fun isHan(cp: Int) = Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN

    /** 切成一组去重的词，保持出现顺序。 */
    fun tokens(text: String): Set<String> {
        val out = LinkedHashSet<String>()
        val han = StringBuilder()
        val word = StringBuilder()

        fun flushHan() {
            if (han.length == 1) {
                if (han[0] !in FILLER_CHARS) out += han.toString()
            } else {
                for (i in 0 until han.length - 1) {
                    val a = han[i]
                    val b = han[i + 1]
                    val pair = "$a$b"
                    if (a !in FILLER_CHARS && b !in FILLER_CHARS && pair !in FILLER_TOKENS) out += pair
                }
            }
            han.setLength(0)
        }

        fun flushWord() {
            if (word.length >= 2 && word.toString() !in FILLER_TOKENS) out += word.toString()
            word.setLength(0)
        }

        var i = 0
        val s = text.lowercase()
        while (i < s.length) {
            val cp = s.codePointAt(i)
            i += Character.charCount(cp)
            when {
                isHan(cp) -> { flushWord(); han.appendCodePoint(cp) }
                Character.isLetterOrDigit(cp) -> { flushHan(); word.appendCodePoint(cp) }
                else -> { flushHan(); flushWord() }
            }
        }
        flushHan()
        flushWord()
        return out
    }

    /** 只留字母、数字、汉字并转小写，用来比较「是不是同一句话换了标点」。 */
    fun normalize(text: String): String {
        val sb = StringBuilder()
        text.lowercase().forEach { if (it.isLetterOrDigit()) sb.append(it) }
        return sb.toString()
    }

    /** 0..1。一句包含另一句（较短的至少 4 个字）算完全重复，否则看词集合的重合比例。 */
    fun similarity(a: String, b: String): Double {
        val na = normalize(a)
        val nb = normalize(b)
        if (na.isEmpty() || nb.isEmpty()) return 0.0
        val (short, long) = if (na.length <= nb.length) na to nb else nb to na
        if (short.length >= 4 && long.contains(short)) return 1.0
        val ta = tokens(a)
        val tb = tokens(b)
        if (ta.isEmpty() || tb.isEmpty()) return 0.0
        val inter = ta.count { it in tb }
        return inter.toDouble() / (ta.size + tb.size - inter)
    }
}

/** 本地的轻量相关度排序，仓库和测试用的假仓库共用。 */
object MemoryRanker {
    private const val DAY = 24 * 3_600_000L
    private const val PINNED_BOOST = 0.3
    private const val USED_BOOST = 0.2
    private const val USED_WINDOW = 7 * DAY
    private const val UPDATED_BOOST = 0.2
    private const val UPDATED_WINDOW = 30 * DAY
    private const val TAG_WEIGHT = 1.5
    private const val SUBSTRING_BONUS = 1.0
    private const val MAX_SUBSTRING_QUERY = 40

    /**
     * 按 [query] 给 [items] 打分并取前 [limit] 条。
     * [query] 为空：按最近更新的排。非空：内容或标签里一点都没命中的不返回，命中的再叠加置顶、最近用过、最近更新的加权。
     */
    fun rank(items: List<MemoryItem>, query: String, nowMillis: Long, limit: Int): List<MemoryItem> {
        if (limit <= 0) return emptyList()
        if (query.isBlank()) return items.sortedByDescending { it.updatedAtMillis }.take(limit)

        val q = MemoryText.tokens(query)
        val qNorm = MemoryText.normalize(query).takeIf { it.isNotEmpty() && it.length <= MAX_SUBSTRING_QUERY }
        val scale = if (q.isEmpty()) 1.0 else sqrt(q.size.toDouble())

        return items.mapNotNull { item ->
            val content = MemoryText.tokens(item.content)
            val tagNorms = item.tags.map(MemoryText::normalize).filter { it.isNotEmpty() }
            val tagTokens = item.tags.flatMapTo(HashSet()) { MemoryText.tokens(it) }

            var base = q.count { it in content } / scale + TAG_WEIGHT * q.count { it in tagTokens } / scale
            if (qNorm != null) {
                if (MemoryText.normalize(item.content).contains(qNorm)) base += SUBSTRING_BONUS
                if (tagNorms.any { it == qNorm || it.contains(qNorm) }) base += TAG_WEIGHT
            }
            if (base <= 0.0) return@mapNotNull null
            item to base + boost(item, nowMillis)
        }
            .sortedWith(compareByDescending<Pair<MemoryItem, Double>> { it.second }.thenByDescending { it.first.updatedAtMillis })
            .take(limit)
            .map { it.first }
    }

    private fun boost(item: MemoryItem, now: Long): Double {
        var b = if (item.pinned) PINNED_BOOST else 0.0
        item.lastUsedAtMillis?.let { b += decay(now - it, USED_WINDOW) * USED_BOOST }
        b += decay(now - item.updatedAtMillis, UPDATED_WINDOW) * UPDATED_BOOST
        return b
    }

    /** 刚发生是 1，窗口末尾是 0，更久以前或时钟倒退都当作 0 / 1。 */
    private fun decay(ageMillis: Long, window: Long): Double = (1.0 - ageMillis.coerceAtLeast(0L).toDouble() / window).coerceIn(0.0, 1.0)
}
