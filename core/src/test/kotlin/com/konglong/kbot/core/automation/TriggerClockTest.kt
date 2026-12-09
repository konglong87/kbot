package com.konglong.kbot.core.automation

import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TriggerClockTest {
    private val shanghai = ZoneId.of("Asia/Shanghai")
    private val newYork = ZoneId.of("America/New_York")

    private fun at(z: ZoneId, y: Int, mo: Int, d: Int, h: Int, mi: Int) =
        ZonedDateTime.of(y, mo, d, h, mi, 0, 0, z).toInstant().toEpochMilli()

    private fun show(millis: Long, z: ZoneId) = java.time.Instant.ofEpochMilli(millis).atZone(z).toLocalDateTime().toString()

    @Test
    fun `一次性：未来返回自己，过去或此刻返回 null`() {
        val t = at(shanghai, 2026, 12, 10, 8, 30)
        assertEquals(t, TriggerClock.nextRun(Trigger.At(t), t - 1, shanghai))
        assertNull(TriggerClock.nextRun(Trigger.At(t), t, shanghai))
        assertNull(TriggerClock.nextRun(Trigger.At(t), t + 1000, shanghai))
    }

    @Test
    fun `每天：今天还没到就是今天，过了就是明天`() {
        val daily = Trigger.Daily(8, 30)
        val morning = at(shanghai, 2026, 12, 9, 7, 0)
        assertEquals("2026-12-09T08:30", show(TriggerClock.nextRun(daily, morning, shanghai)!!, shanghai))
        val noon = at(shanghai, 2026, 12, 9, 12, 0)
        assertEquals("2026-12-10T08:30", show(TriggerClock.nextRun(daily, noon, shanghai)!!, shanghai))
    }

    @Test
    fun `每天：恰好在点上，下一次是明天，不会连发`() {
        val exact = at(shanghai, 2026, 12, 9, 8, 30)
        assertEquals("2026-12-10T08:30", show(TriggerClock.nextRun(Trigger.Daily(8, 30), exact, shanghai)!!, shanghai))
    }

    @Test
    fun `跨天跨月跨年`() {
        val late = at(shanghai, 2026, 12, 31, 23, 50)
        assertEquals("2027-01-01T00:10", show(TriggerClock.nextRun(Trigger.Daily(0, 10), late, shanghai)!!, shanghai))
    }

    @Test
    fun `每周：挑最近的那个星期几`() {
        // 2026-12-09 是周三
        val wed = at(shanghai, 2026, 12, 9, 12, 0)
        val weekly = Trigger.Weekly(setOf(1, 5), 9, 0) // 周一、周五
        assertEquals("2026-12-11T09:00", show(TriggerClock.nextRun(weekly, wed, shanghai)!!, shanghai))
        val sat = at(shanghai, 2026, 12, 12, 12, 0)
        assertEquals("2026-12-14T09:00", show(TriggerClock.nextRun(weekly, sat, shanghai)!!, shanghai))
    }

    @Test
    fun `每周：只选今天且已过点，要等下周同一天`() {
        val wedLate = at(shanghai, 2026, 12, 9, 12, 0)
        assertEquals("2026-12-16T09:00", show(TriggerClock.nextRun(Trigger.Weekly(setOf(3), 9, 0), wedLate, shanghai)!!, shanghai))
    }

    @Test
    fun `每周：星期几不合法或为空时没有下一次`() {
        assertNull(TriggerClock.nextRun(Trigger.Weekly(emptySet(), 9, 0), 0, shanghai))
        assertNull(TriggerClock.nextRun(Trigger.Weekly(setOf(9), 9, 0), 0, shanghai))
    }

    @Test
    fun `间隔：现在加上间隔，小于 15 分钟按 15 算`() {
        assertEquals(1_000L + 60 * 60_000L, TriggerClock.nextRun(Trigger.Interval(60), 1_000, shanghai))
        assertEquals(1_000L + 15 * 60_000L, TriggerClock.nextRun(Trigger.Interval(5), 1_000, shanghai))
    }

    @Test
    fun `通知和任务跑完触发没有时间`() {
        assertNull(TriggerClock.nextRun(Trigger.OnNotification(), 0, shanghai))
        assertNull(TriggerClock.nextRun(Trigger.OnSessionFinished(), 0, shanghai))
    }

    @Test
    fun `夏令时开始：2 点半不存在，顺延到 3 点半，且只触发一次`() {
        // 美东 2026-03-08 凌晨 2:00 直接跳到 3:00
        val before = at(newYork, 2026, 3, 8, 0, 0)
        val first = TriggerClock.nextRun(Trigger.Daily(2, 30), before, newYork)!!
        assertEquals("2026-03-08T03:30", show(first, newYork))
        val second = TriggerClock.nextRun(Trigger.Daily(2, 30), first, newYork)!!
        assertEquals("2026-03-09T02:30", show(second, newYork))
    }

    @Test
    fun `夏令时结束：1 点半出现两次，只在先出现的那次触发`() {
        // 美东 2026-11-01 凌晨 2:00 回拨到 1:00，1:30 出现两次
        val before = at(newYork, 2026, 11, 1, 0, 0)
        val first = TriggerClock.nextRun(Trigger.Daily(1, 30), before, newYork)!!
        val second = TriggerClock.nextRun(Trigger.Daily(1, 30), first, newYork)!!
        assertEquals("2026-11-02T01:30", show(second, newYork))
        assertTrue(second - first in 24 * 3_600_000L..26 * 3_600_000L)
    }

    @Test
    fun `换时区后按新时区算`() {
        val now = at(shanghai, 2026, 12, 9, 12, 0)
        val inShanghai = TriggerClock.nextRun(Trigger.Daily(20, 0), now, shanghai)!!
        val inNewYork = TriggerClock.nextRun(Trigger.Daily(20, 0), now, newYork)!!
        assertTrue(inNewYork != inShanghai)
    }

    @Test
    fun `校验`() {
        assertNotNull(TriggerClock.validate(Trigger.At(100), 200))
        assertNull(TriggerClock.validate(Trigger.At(300), 200))
        assertNotNull(TriggerClock.validate(Trigger.Daily(24, 0), 0))
        assertNotNull(TriggerClock.validate(Trigger.Daily(8, 60), 0))
        assertNotNull(TriggerClock.validate(Trigger.Weekly(emptySet(), 8, 0), 0))
        assertNotNull(TriggerClock.validate(Trigger.Weekly(setOf(0), 8, 0), 0))
        assertNotNull(TriggerClock.validate(Trigger.Interval(14), 0))
        assertNull(TriggerClock.validate(Trigger.Interval(15), 0))
    }

    private fun auto(trigger: Trigger, next: Long?, last: Long? = null, enabled: Boolean = true) =
        Automation("a", "b", "t", "p", trigger, nextRunAtMillis = next, lastRunAtMillis = last, enabled = enabled, createdAtMillis = 0, updatedAtMillis = 0)

    @Test
    fun `补跑：一次性错过 6 小时内补，更久不补，已经跑过不补`() {
        val a = auto(Trigger.At(1000), 1000)
        assertTrue(MissedRunPolicy.shouldCatchUp(a, 1000 + 3_600_000L))
        assertTrue(!MissedRunPolicy.shouldCatchUp(a, 1000 + MissedRunPolicy.ONCE_GRACE_MILLIS + 1))
        assertTrue(!MissedRunPolicy.shouldCatchUp(a.copy(lastRunAtMillis = 1000), 2000))
        assertTrue(!MissedRunPolicy.shouldCatchUp(a, 500))
    }

    @Test
    fun `补跑：周期任务只补半小时内的，停用的和靠通知触发的不补`() {
        val d = auto(Trigger.Daily(8, 0), 10_000)
        assertTrue(MissedRunPolicy.shouldCatchUp(d, 10_000 + 10 * 60_000L))
        assertTrue(!MissedRunPolicy.shouldCatchUp(d, 10_000 + 31 * 60_000L))
        assertTrue(!MissedRunPolicy.shouldCatchUp(d.copy(enabled = false), 10_000 + 1000))
        assertTrue(!MissedRunPolicy.shouldCatchUp(auto(Trigger.OnNotification(), 10_000), 20_000))
    }

    @Test
    fun `人话描述`() {
        val now = at(shanghai, 2026, 12, 9, 12, 0)
        assertEquals("每天 08:30", TriggerText.describe(Trigger.Daily(8, 30), now, shanghai))
        assertEquals("每工作日 09:00", TriggerText.describe(Trigger.Weekly(setOf(1, 2, 3, 4, 5), 9, 0), now, shanghai))
        assertEquals("每周一、周三 09:00", TriggerText.describe(Trigger.Weekly(setOf(3, 1), 9, 0), now, shanghai))
        assertEquals("每隔 2 小时", TriggerText.describe(Trigger.Interval(120), now, shanghai))
        assertEquals("每隔 45 分钟", TriggerText.describe(Trigger.Interval(45), now, shanghai))
        assertEquals("一次：明天 周四 08:30", TriggerText.describe(Trigger.At(at(shanghai, 2026, 12, 10, 8, 30)), now, shanghai))
        assertEquals("收到「任意应用」含「验证码」的通知时", TriggerText.describe(Trigger.OnNotification(null, "验证码"), now, shanghai))
        assertEquals("这个 bot 的任务跑完时", TriggerText.describe(Trigger.OnSessionFinished(), now, shanghai))
    }
}
