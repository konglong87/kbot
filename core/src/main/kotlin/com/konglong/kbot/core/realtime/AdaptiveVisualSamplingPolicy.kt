package com.konglong.kbot.core.realtime

/** Bounded visual freshness policy. Security and duplicate checks remain in VisualFrameGate. */
class AdaptiveVisualSamplingPolicy(
    private val minimumIntervalMs: Long = 1_000,
    private val maximumIntervalMs: Long = 4_000,
    private val fastIntervalMs: Long = 1_000,
) {
    init { require(minimumIntervalMs > 0 && maximumIntervalMs >= minimumIntervalMs && fastIntervalMs >= minimumIntervalMs) }
    private var lastRevision = Long.MIN_VALUE
    private var lastSentAt = Long.MIN_VALUE
    private var weakNetwork = false
    private var failureCount = 0

    @Synchronized
    fun shouldSend(revision: Long, nowMs: Long, toolRunning: Boolean = false): Boolean {
        if (revision == lastRevision) return false
        val interval = when {
            weakNetwork || failureCount >= 2 -> maximumIntervalMs
            toolRunning -> fastIntervalMs
            else -> minimumIntervalMs
        }
        return lastSentAt == Long.MIN_VALUE || nowMs - lastSentAt >= interval
    }

    @Synchronized fun markSent(revision: Long, nowMs: Long) { lastRevision = revision; lastSentAt = nowMs; failureCount = 0 }
    @Synchronized fun markFailure() { failureCount = (failureCount + 1).coerceAtMost(3) }
    @Synchronized fun setWeakNetwork(value: Boolean) { weakNetwork = value }
    @Synchronized fun reset() { lastRevision = Long.MIN_VALUE; lastSentAt = Long.MIN_VALUE; failureCount = 0; weakNetwork = false }
}
