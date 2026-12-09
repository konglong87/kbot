package com.konglong.kbot.core.screen

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FifoDisplayArbiterTest {
    @Test
    fun `同一块屏按先后排队`() = runTest {
        val arbiter = FifoDisplayArbiter()
        val a = arbiter.acquire(DisplayTarget.Main, "a")
        val b = async { arbiter.acquire(DisplayTarget.Main, "b") }
        val c = async { arbiter.acquire(DisplayTarget.Main, "c") }
        yield()
        assertEquals(DisplayOccupancy("a", listOf("b", "c")), arbiter.occupancy.value[DisplayTarget.Main])
        assertFalse(b.isCompleted)

        a.release()
        val bl = b.await()
        assertEquals("b", arbiter.occupancy.value[DisplayTarget.Main]?.holder)
        bl.release()
        c.await().release()
        assertTrue(arbiter.occupancy.value.isEmpty())
    }

    @Test
    fun `不同屏互不影响，同一 session 可重入`() = runTest {
        val arbiter = FifoDisplayArbiter()
        arbiter.acquire(DisplayTarget.Main, "a")
        arbiter.acquire(DisplayTarget.Virtual(7), "b")
        arbiter.acquire(DisplayTarget.Main, "a")
        assertEquals("a", arbiter.occupancy.value[DisplayTarget.Main]?.holder)
        assertEquals("b", arbiter.occupancy.value[DisplayTarget.Virtual(7)]?.holder)
    }

    @Test
    fun `排队中取消会出队`() = runTest {
        val arbiter = FifoDisplayArbiter()
        val a = arbiter.acquire(DisplayTarget.Main, "a")
        val b = async { arbiter.acquire(DisplayTarget.Main, "b") }
        val c = async { arbiter.acquire(DisplayTarget.Main, "c") }
        yield()
        b.cancel()
        yield()
        assertEquals(listOf("c"), arbiter.occupancy.value[DisplayTarget.Main]?.queue)
        a.release()
        assertEquals("c", c.await().sessionId)
    }
}
