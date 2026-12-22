package com.konglong.kbot.core.metrics

import kotlin.math.ceil

/** One voice/realtime turn measured from a monotonic clock. Values are relative milliseconds. */
data class RealtimeTurnMetrics(
    val connectionSetupMs: Long? = null,
    val firstTextDeltaMs: Long? = null,
    val firstAudioMs: Long? = null,
    val firstSpeakerWriteMs: Long? = null,
    val bargeStopMs: Long? = null,
    val completedMs: Long? = null,
    val reconnectCount: Int = 0,
    val reconnectTotalMs: Long = 0,
)

data class RealtimeMetricsSummary(
    val samples: Int,
    val p50FirstAudioMs: Long?,
    val p95FirstAudioMs: Long?,
    val p50FirstSpeakerWriteMs: Long?,
    val p95FirstSpeakerWriteMs: Long?,
    val p50CompletedMs: Long?,
    val p95CompletedMs: Long?,
    val reconnectCount: Int,
    val reconnectTotalMs: Long,
)

class RealtimeMetricsRecorder(private val clock: () -> Long) {
    private var startedAt: Long? = null
    private var setup: Long? = null
    private var firstText: Long? = null
    private var firstAudio: Long? = null
    private var firstWrite: Long? = null
    private var stopped: Long? = null
    private var completed: Long? = null
    private var reconnects = 0
    private var reconnectTotal = 0L

    fun start() { startedAt = clock(); setup = null; firstText = null; firstAudio = null; firstWrite = null; stopped = null; completed = null; reconnects = 0; reconnectTotal = 0 }
    fun markConnectionSetup() { if (setup == null) setup = elapsed() }
    fun markFirstText() { if (firstText == null) firstText = elapsed() }
    fun markFirstAudio() { if (firstAudio == null) firstAudio = elapsed() }
    fun markFirstSpeakerWrite() { if (firstWrite == null) firstWrite = elapsed() }
    fun markBargeStop() { if (stopped == null) stopped = elapsed() }
    fun markCompleted() { if (completed == null) completed = elapsed() }
    fun markReconnect(delayMs: Long) { reconnects++; reconnectTotal += delayMs }
    fun snapshot(): RealtimeTurnMetrics = RealtimeTurnMetrics(connectionSetupMs = setup, firstTextDeltaMs = firstText, firstAudioMs = firstAudio, firstSpeakerWriteMs = firstWrite, bargeStopMs = stopped, completedMs = completed, reconnectCount = reconnects, reconnectTotalMs = reconnectTotal)
    private fun elapsed(): Long? = startedAt?.let { (clock() - it).coerceAtLeast(0) }
}

object RealtimeMetricsAggregator {
    fun summarize(turns: List<RealtimeTurnMetrics>): RealtimeMetricsSummary {
        fun values(selector: (RealtimeTurnMetrics) -> Long?) = turns.mapNotNull(selector).sorted()
        fun percentile(values: List<Long>, p: Double): Long? = values.takeIf { it.isNotEmpty() }?.let { it[(ceil(it.size * p).toInt() - 1).coerceIn(it.indices)] }
        val audio = values { it.firstAudioMs }
        val write = values { it.firstSpeakerWriteMs }
        val done = values { it.completedMs }
        return RealtimeMetricsSummary(turns.size, percentile(audio, .50), percentile(audio, .95), percentile(write, .50), percentile(write, .95), percentile(done, .50), percentile(done, .95), turns.sumOf { it.reconnectCount }, turns.sumOf { it.reconnectTotalMs })
    }
}
