package com.konglong.kbot.core.automation

/** 记着哪些 session 是自动任务开出来的、处在第几层，用来拦住「自己触发自己」和无限接力。 */
class ChainGuard(
    /** 自动任务接力最多几层：用户手动发起的 session 是 0 层，它触发的自动任务是 1 层，依此类推。 */
    val maxDepth: Int = 3,
    private val capacity: Int = 256,
) {
    private data class Origin(val automationId: String, val depth: Int)

    private val origins = object : LinkedHashMap<String, Origin>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Origin>?) = size > capacity
    }

    sealed interface Decision {
        /** 允许触发，新开出来的 session 属于 [depth] 层。 */
        data class Allow(val depth: Int) : Decision
        data class Block(val reason: String) : Decision
    }

    /** 某个 session 跑完，能不能触发 [automationId]。 */
    fun evaluate(automationId: String, finishedSessionId: String): Decision {
        val origin = synchronized(origins) { origins[finishedSessionId] }
        if (origin?.automationId == automationId) return Decision.Block("自动任务不会被自己产生的任务触发")
        val depth = (origin?.depth ?: 0) + 1
        if (depth > maxDepth) return Decision.Block("自动任务接力已经到第 $maxDepth 层，不再继续")
        return Decision.Allow(depth)
    }

    /** [automationId] 把活派给了 [sessionId]，它在第 [depth] 层。 */
    fun record(sessionId: String, automationId: String, depth: Int) {
        synchronized(origins) { origins[sessionId] = Origin(automationId, depth) }
    }

    fun depthOf(sessionId: String): Int = synchronized(origins) { origins[sessionId]?.depth ?: 0 }

    fun originOf(sessionId: String): String? = synchronized(origins) { origins[sessionId]?.automationId }
}

/** 同一个键在 [minGapMillis] 内只放行一次。 */
class Throttle(private val minGapMillis: Long) {
    private val last = HashMap<String, Long>()

    fun tryAcquire(key: String, nowMillis: Long): Boolean = synchronized(last) {
        val prev = last[key]
        if (prev != null && nowMillis - prev in 0 until minGapMillis) return false
        last[key] = nowMillis
        if (last.size > 512) last.entries.removeIf { nowMillis - it.value > minGapMillis }
        true
    }
}
