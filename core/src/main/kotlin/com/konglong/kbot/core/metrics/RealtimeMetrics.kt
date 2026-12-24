package com.konglong.kbot.core.metrics

/**
 * One spoken turn. Unless noted, values are milliseconds after the server reported the end of speech.
 * No audio, text, screen content or tool arguments.
 */
data class RealtimeTurnMetrics(
    /** From the last locally detected voice to the server's end-of-speech event. Unknown when local detection was off. */
    val endpointMs: Long? = null,
    val firstReplyMs: Long? = null,
    val firstToolMs: Long? = null,
    /** The last tool result of the turn was handed to the transport. */
    val lastToolResultMs: Long? = null,
    val firstAudioMs: Long? = null,
    val firstSpeakerWriteMs: Long? = null,
    /** From the server's start-of-speech event until local playback and tools were stopped. */
    val bargeStopMs: Long? = null,
    val completedMs: Long? = null,
    val tools: Int = 0,
) {
    fun line() = "endpointMs=$endpointMs firstReplyMs=$firstReplyMs firstToolMs=$firstToolMs lastToolResultMs=$lastToolResultMs " +
        "firstAudioMs=$firstAudioMs firstWriteMs=$firstSpeakerWriteMs bargeStopMs=$bargeStopMs completedMs=$completedMs tools=$tools"
}

data class RealtimeMetricsSummary(
    val samples: Int,
    val p50EndpointMs: Long?,
    val p95EndpointMs: Long?,
    val p50FirstToolMs: Long?,
    val p95FirstToolMs: Long?,
    val p50FirstAudioMs: Long?,
    val p95FirstAudioMs: Long?,
    val p50FirstSpeakerWriteMs: Long?,
    val p95FirstSpeakerWriteMs: Long?,
    val p50BargeStopMs: Long?,
    val p95BargeStopMs: Long?,
    val p50CompletedMs: Long?,
    val p95CompletedMs: Long?,
)

/** Measures each turn of one connection. Marks may come from the receive loop, the tool queue and the speaker. */
class RealtimeMetricsRecorder(
    private val clock: () -> Long,
    private val trace: (String) -> Unit = {},
) {
    private var startedAt: Long? = null
    private var current = RealtimeTurnMetrics()
    private val turns = ArrayDeque<RealtimeTurnMetrics>()

    /** The user finished speaking. [lastVoiceAt] uses the same clock and is ignored when implausibly old. */
    @Synchronized fun start(lastVoiceAt: Long? = null) {
        finish()
        val now = clock()
        startedAt = now
        current = RealtimeTurnMetrics(endpointMs = lastVoiceAt?.let { now - it }?.takeIf { it in 0..MAX_ENDPOINT_MS })
    }

    @Synchronized fun markReply() = mark({ firstReplyMs }) { copy(firstReplyMs = it) }
    @Synchronized fun markTool() { mark({ firstToolMs }) { copy(firstToolMs = it) }; if (startedAt != null) current = current.copy(tools = current.tools + 1) }
    @Synchronized fun markToolResult() = mark({ null }) { copy(lastToolResultMs = it) }
    @Synchronized fun markFirstAudio() = mark({ firstAudioMs }) { copy(firstAudioMs = it) }
    @Synchronized fun markFirstSpeakerWrite() = mark({ firstSpeakerWriteMs }) { copy(firstSpeakerWriteMs = it) }
    @Synchronized fun markBargeStop(tookMs: Long) { if (startedAt != null) current = current.copy(bargeStopMs = tookMs) }
    @Synchronized fun markCompleted() = mark({ completedMs }) { copy(completedMs = it) }

    /** Closes the running turn, if any. The last spoken audio may still be playing, so this waits for the next turn or hang-up. */
    @Synchronized fun finish() {
        if (startedAt == null) return
        startedAt = null
        turns += current
        if (turns.size > MAX_TURNS) turns.removeFirst()
        trace("turn=done ${current.line()}")
    }

    @Synchronized fun summary(): RealtimeMetricsSummary = RealtimeMetricsAggregator.summarize(turns.toList())

    private inline fun mark(existing: RealtimeTurnMetrics.() -> Long?, set: RealtimeTurnMetrics.(Long) -> RealtimeTurnMetrics) {
        val from = startedAt ?: return
        if (current.existing() == null) current = current.set((clock() - from).coerceAtLeast(0))
    }

    private companion object {
        const val MAX_ENDPOINT_MS = 5_000L
        const val MAX_TURNS = 200
    }
}

object RealtimeMetricsAggregator {
    fun summarize(turns: List<RealtimeTurnMetrics>): RealtimeMetricsSummary {
        fun p(at: Double, selector: (RealtimeTurnMetrics) -> Long?) = percentile(turns.mapNotNull(selector), at)
        return RealtimeMetricsSummary(
            samples = turns.size,
            p50EndpointMs = p(.50) { it.endpointMs }, p95EndpointMs = p(.95) { it.endpointMs },
            p50FirstToolMs = p(.50) { it.firstToolMs }, p95FirstToolMs = p(.95) { it.firstToolMs },
            p50FirstAudioMs = p(.50) { it.firstAudioMs }, p95FirstAudioMs = p(.95) { it.firstAudioMs },
            p50FirstSpeakerWriteMs = p(.50) { it.firstSpeakerWriteMs }, p95FirstSpeakerWriteMs = p(.95) { it.firstSpeakerWriteMs },
            p50BargeStopMs = p(.50) { it.bargeStopMs }, p95BargeStopMs = p(.95) { it.bargeStopMs },
            p50CompletedMs = p(.50) { it.completedMs }, p95CompletedMs = p(.95) { it.completedMs },
        )
    }
}
