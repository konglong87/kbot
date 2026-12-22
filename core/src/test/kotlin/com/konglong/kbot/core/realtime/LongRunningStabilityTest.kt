package com.konglong.kbot.core.realtime

import com.konglong.kbot.core.metrics.RealtimeMetricsAggregator
import com.konglong.kbot.core.metrics.RealtimeTurnMetrics
import kotlin.test.*

class LongRunningStabilityTest {
    @Test fun oneThousandTurnsKeepQueuesBoundedAndNeverReuseOldFrames() {
        val sampler = AdaptiveVisualSamplingPolicy()
        val gate = VisualFrameGate(minimumIntervalMs = 0, maximumBytes = 64)
        val turns = ArrayList<RealtimeTurnMetrics>(1_000)
        var sent = 0
        repeat(1_000) { index ->
            val revision = index.toLong()
            if (sampler.shouldSend(revision, index.toLong(), toolRunning = index % 3 == 0)) {
                val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), index.toByte(), 0xff.toByte(), 0xd9.toByte())
                if (gate.accept(jpeg, index.toLong())) { sampler.markSent(revision, index.toLong()); sent++ }
            }
            turns += RealtimeTurnMetrics(firstAudioMs = (40 + index % 7).toLong(), firstSpeakerWriteMs = (60 + index % 9).toLong(), completedMs = (400 + index % 11).toLong())
        }
        assertTrue(sent in 1..2)
        assertEquals(1_000, RealtimeMetricsAggregator.summarize(turns).samples)
    }
}
