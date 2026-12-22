package com.konglong.kbot.core.metrics

import kotlin.test.*

class RealtimeMetricsTest {
    @Test fun summaryCalculatesP50AndP95() {
        val turns = (1L..20L).map { RealtimeTurnMetrics(firstAudioMs = it, firstSpeakerWriteMs = it + 1, completedMs = it + 2) }
        val result = RealtimeMetricsAggregator.summarize(turns)
        assertEquals(20, result.samples)
        assertEquals(10, result.p50FirstAudioMs)
        assertEquals(19, result.p95FirstAudioMs)
    }
}
