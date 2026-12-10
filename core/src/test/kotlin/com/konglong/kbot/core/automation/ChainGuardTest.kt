package com.konglong.kbot.core.automation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ChainGuardTest {
    @Test
    fun `用户自己发起的 session 触发的自动任务是第 1 层`() {
        val g = ChainGuard()
        assertEquals(ChainGuard.Decision.Allow(1), g.evaluate("A", "user-session"))
    }

    @Test
    fun `自动任务产生的 session 跑完，不能再触发这个自动任务`() {
        val g = ChainGuard()
        g.record("s1", "A", 1)
        assertIs<ChainGuard.Decision.Block>(g.evaluate("A", "s1"))
    }

    @Test
    fun `别的自动任务可以接力，层数递增`() {
        val g = ChainGuard()
        g.record("s1", "A", 1)
        assertEquals(ChainGuard.Decision.Allow(2), g.evaluate("B", "s1"))
    }

    @Test
    fun `接力到上限就停`() {
        val g = ChainGuard(maxDepth = 3)
        g.record("s3", "C", 3)
        assertIs<ChainGuard.Decision.Block>(g.evaluate("D", "s3"))
        g.record("s2", "B", 2)
        assertEquals(ChainGuard.Decision.Allow(3), g.evaluate("D", "s2"))
    }

    @Test
    fun `环形接力 A→B→A 最多跑到上限`() {
        val g = ChainGuard(maxDepth = 3)
        var from = "user"
        var depthReached = 0
        val order = listOf("A", "B", "A", "B", "A", "B")
        for ((i, id) in order.withIndex()) {
            val d = g.evaluate(id, from)
            if (d !is ChainGuard.Decision.Allow) break
            from = "s$i"
            g.record(from, id, d.depth)
            depthReached = d.depth
        }
        assertEquals(3, depthReached)
    }

    @Test
    fun `记录有上限，最老的会被挤掉`() {
        val g = ChainGuard(capacity = 2)
        g.record("s1", "A", 1)
        g.record("s2", "A", 1)
        g.record("s3", "A", 1)
        assertEquals(0, g.depthOf("s1"))
        assertEquals(1, g.depthOf("s3"))
    }

    @Test
    fun `节流：间隔内只放行一次，换键或过了间隔再放行`() {
        val t = Throttle(1000)
        assertTrue(t.tryAcquire("k", 0))
        assertFalse(t.tryAcquire("k", 999))
        assertTrue(t.tryAcquire("other", 999))
        assertTrue(t.tryAcquire("k", 1000))
    }
}
