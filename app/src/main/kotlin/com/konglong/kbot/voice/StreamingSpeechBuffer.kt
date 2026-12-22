package com.konglong.kbot.voice

/** Determine boundaries in the original stream. SpeechText.clean adds punctuation, so only clean committed spans. */
class StreamingSpeechBuffer(private val limit: Int = SpeechText.DEFAULT_CHUNK) {
    init { require(limit >= 8) }
    private val pending = StringBuilder()
    private var fenced = false
    private var skipLine = false
    var consumed = 0
        private set

    fun append(delta: String): List<String> = buildList {
        for (c in delta) {
            if (skipLine) {
                consumed++
                if (c == '\n') skipLine = false
                continue
            }
            if (c.isWhitespace() && pending.lastOrNull() == '.' && !fenced) commit(pending.length)
            pending.append(c)
            when {
                c in "`~" && SpeechText.fence.containsMatchIn(pending) -> {
                    fenced = !fenced
                    if (fenced) add(SpeechText.CODE_PLACEHOLDER)
                    skipLine = true
                    discard()
                }
                fenced -> if (c == '\n' || pending.length >= limit) discard()
                c == '\n' || c in SpeechText.END_MARKS && !insideUrl(c) -> commit(pending.length)
                pending.length >= limit && !c.isHighSurrogate() -> {
                    val soft = pending.indexOfLast { it in SpeechText.SOFT_MARKS || it == ' ' }
                    commit(if (soft >= limit / 2) soft + 1 else pending.length)
                }
            }
        }
    }

    private fun insideUrl(c: Char): Boolean = c in "!?;" && (c == '!' && pending.length == 1 ||
        pending.substring(pending.indexOfLast { it.isWhitespace() } + 1).contains("://"))

    private fun MutableList<String>.commit(length: Int) {
        val raw = pending.substring(0, length)
        if (raw.any { !it.isWhitespace() && it !in SpeechText.END_MARKS }) addAll(SpeechText.prepare(raw, limit))
        pending.delete(0, length)
        consumed += length
    }

    private fun discard() { consumed += pending.length; pending.clear() }
    fun flush(): List<String> {
        if (fenced || pending.isEmpty()) return emptyList()
        val result = ArrayList<String>()
        with(result) { commit(pending.length) }
        return result
    }
    fun clear() { pending.clear(); fenced = false; skipLine = false; consumed = 0 }
}
