package com.konglong.kbot.ui.dashboard

import com.konglong.kbot.core.screen.Screenshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ThumbnailRefresherTest {
    private fun shot(tag: Int) = Screenshot("image/png", byteArrayOf(tag.toByte()), 10, 20)

    @Test
    fun `按顺序一块屏一块屏地抓，结果按 session 存`() = runTest {
        val seen = mutableListOf<Int>()
        val r = ThumbnailRefresher({ id -> seen += id; shot(id) })
        r.refreshOnce(listOf("a" to 5, "b" to 6))
        assertEquals(listOf(5, 6), seen)
        assertEquals(setOf("a", "b"), r.shots.value.keys)
    }

    @Test
    fun `抓不到或抛错就保留上一张，不影响其他屏`() = runTest {
        var fail = false
        val r = ThumbnailRefresher({ id -> if (fail && id == 5) throw IllegalStateException("屏没了") else shot(id) })
        r.refreshOnce(listOf("a" to 5, "b" to 6))
        val first = r.shots.value.getValue("a")
        fail = true
        r.refreshOnce(listOf("a" to 5, "b" to 6))
        assertTrue(first === r.shots.value.getValue("a"))
        assertEquals(setOf("a", "b"), r.shots.value.keys)
    }

    @Test
    fun `不再需要的 session 的图被清掉`() = runTest {
        val r = ThumbnailRefresher({ shot(1) })
        r.refreshOnce(listOf("a" to 5, "b" to 6))
        r.refreshOnce(listOf("b" to 6))
        assertEquals(setOf("b"), r.shots.value.keys)
    }

    @Test
    fun `两轮之间隔着节流间隔，取消后不再抓`() = runTest {
        var count = 0
        val r = ThumbnailRefresher({ count++; shot(1) }, intervalMillis = 1000)
        val job = backgroundScope.launch { r.run { listOf("a" to 5) } }
        runCurrent()
        assertEquals(1, count)
        advanceTimeBy(999)
        assertEquals(1, count)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(2, count)
        job.cancel()
        advanceTimeBy(5000)
        runCurrent()
        assertEquals(2, count)
    }
}
