package com.konglong.kbot.remote.auth

/**
 * 配对码输错的限流。
 * - 每个来源（IP）连续错 [maxFailures] 次，锁 [baseLockMillis]；再犯锁的时间翻倍，最多 [maxLockMillis]。
 * - 配对成功后该来源的记录清零。
 * 线程安全。
 */
class FailureLimiter(
    private val clock: () -> Long,
    private val maxFailures: Int = 5,
    private val baseLockMillis: Long = 60_000,
    private val maxLockMillis: Long = 15 * 60_000,
    private val maxTracked: Int = 256,
) {
    private class Entry(var failures: Int = 0, var level: Int = 0, var lockedUntil: Long = 0, var touched: Long = 0)

    private val entries = LinkedHashMap<String, Entry>()

    /** 还要锁多久（毫秒）；没被锁返回 0。 */
    @Synchronized
    fun lockedForMillis(source: String): Long {
        val now = clock()
        val e = entries[source] ?: return fullyLockedForMillis(now)
        return (e.lockedUntil - now).coerceAtLeast(0)
    }

    /** 表满了、而且每条记录都还在锁定期：新来源不再收，等最早解锁的那条。 */
    private fun fullyLockedForMillis(now: Long): Long {
        if (entries.size < maxTracked) return 0
        val earliest = entries.values.minOf { it.lockedUntil }
        return (earliest - now).coerceAtLeast(0)
    }

    /** 记一次失败，返回这次之后该来源被锁的毫秒数（没锁返回 0）。 */
    @Synchronized
    fun recordFailure(source: String): Long {
        val now = clock()
        prune(now)
        if (source !in entries) {
            val full = fullyLockedForMillis(now)
            if (full > 0) return full
        }
        val e = entries.getOrPut(source) { Entry() }
        e.touched = now
        e.failures++
        if (e.failures >= maxFailures) {
            val lock = (baseLockMillis shl e.level.coerceAtMost(20)).coerceAtMost(maxLockMillis)
            e.lockedUntil = now + lock
            e.failures = 0
            e.level++
            return lock
        }
        return 0
    }

    @Synchronized
    fun recordSuccess(source: String) {
        entries.remove(source)
    }

    /** 还能再错几次才会被锁。 */
    @Synchronized
    fun remainingAttempts(source: String): Int = maxFailures - (entries[source]?.failures ?: 0)

    private fun prune(now: Long) {
        if (entries.size < maxTracked) return
        val it = entries.entries.iterator()
        while (it.hasNext()) {
            val e = it.next().value
            // 锁已过期、且很久没动静的记录可以忘掉
            if (e.lockedUntil < now && now - e.touched > maxLockMillis) it.remove()
        }
        // 还是太多就丢最老的、没在锁定期的；全在锁定期就一条都不丢（由调用方拒绝新来源）
        if (entries.size >= maxTracked) {
            val victim = entries.entries.firstOrNull { it.value.lockedUntil <= now }
            if (victim != null) entries.remove(victim.key)
        }
    }
}
