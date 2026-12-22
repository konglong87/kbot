package com.konglong.kbot.core.realtime

import kotlin.test.*

class AdaptiveVisualSamplingPolicyTest {
    @Test fun duplicateRevisionIsRejected() {
        val p = AdaptiveVisualSamplingPolicy(); assertTrue(p.shouldSend(1, 0)); p.markSent(1, 0); assertFalse(p.shouldSend(1, 5_000))
    }
    @Test fun weakNetworkSlowsSampling() {
        val p = AdaptiveVisualSamplingPolicy(); assertTrue(p.shouldSend(1, 0)); p.markSent(1, 0); p.setWeakNetwork(true)
        assertFalse(p.shouldSend(2, 1_000)); assertTrue(p.shouldSend(2, 4_000))
    }
    @Test fun toolWorkUsesFastBoundedInterval() {
        val p = AdaptiveVisualSamplingPolicy(); assertTrue(p.shouldSend(1, 0)); p.markSent(1, 0)
        assertFalse(p.shouldSend(2, 999)); assertTrue(p.shouldSend(2, 1_000))
    }
}
