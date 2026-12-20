package com.konglong.kbot.core.realtime

import kotlin.math.min
import kotlin.random.Random

/** Bounded reconnect delay only; it never replays audio or tool calls. */
class ReconnectPolicy(
    private val baseMs: Long = BASE_MS,
    private val maximumMs: Long = MAX_MS,
    private val maxAttempts: Int = MAX_ATTEMPTS,
    private val jitter: (Long) -> Long = { cap -> Random.nextLong(cap + 1) },
) {
    init { require(baseMs > 0 && maximumMs >= baseMs && maxAttempts > 0) }
    private var attempts = 0
    val attemptCount get() = attempts

    fun nextDelayMs(): Long? {
        if (attempts >= maxAttempts) return null
        val shift = attempts.coerceAtMost(MAX_SHIFT)
        val cap = min(maximumMs, baseMs * (1L shl shift))
        attempts++
        return jitter(cap).coerceIn(0, cap)
    }

    fun reset() { attempts = 0 }

    private companion object {
        const val BASE_MS = 250L
        const val MAX_MS = 8_000L
        const val MAX_ATTEMPTS = 6
        const val MAX_SHIFT = 10
    }
}
