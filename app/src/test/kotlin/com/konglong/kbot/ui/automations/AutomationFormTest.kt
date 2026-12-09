package com.konglong.kbot.ui.automations

import com.konglong.kbot.core.automation.Automation
import com.konglong.kbot.core.automation.Trigger
import com.konglong.kbot.core.session.DisplayMode
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AutomationFormTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val now = ZonedDateTime.of(2026, 12, 9, 20, 0, 0, 0, zone).toInstant().toEpochMilli()

    private fun form(block: AutomationForm.() -> AutomationForm = { this }) =
        AutomationForm(botId = "b1", prompt = "打开设置，点「显示」", date = LocalDate.of(2026, 12, 10), hour = 8, minute = 30).block()

    private fun AutomationForm.trigger() = (toTrigger(zone, now) as TriggerResult.Valid).trigger

    @Test
    fun `一次：日期加时分按手机时区换算`() {
        val t = form { copy(kind = TriggerKind.ONCE) }.trigger()
        assertEquals(Trigger.At(ZonedDateTime.of(2026, 12, 10, 8, 30, 0, 0, zone).toInstant().toEpochMilli()), t)
    }

    @Test
    fun `一次：已经过去的时间不让保存`() {
        val f = form { copy(kind = TriggerKind.ONCE, date = LocalDate.of(2026, 12, 9), hour = 19) }
        assertIs<TriggerResult.Invalid>(f.toTrigger(zone, now))
        assertNotNull(f.problem(zone, now))
    }

    @Test
    fun `每天、每周、通知、任务跑完`() {
        assertEquals(Trigger.Daily(8, 30), form { copy(kind = TriggerKind.DAILY) }.trigger())
        assertEquals(Trigger.Weekly(setOf(1, 2), 8, 30), form { copy(kind = TriggerKind.WEEKLY, weekdays = setOf(1, 2)) }.trigger())
        assertEquals(
            Trigger.OnNotification("com.bank", "验证码"),
            form { copy(kind = TriggerKind.NOTIFICATION, notifyPackage = " com.bank ", keyword = "验证码 ") }.trigger(),
        )
        assertEquals(Trigger.OnNotification(null, null), form { copy(kind = TriggerKind.NOTIFICATION) }.trigger())
        assertEquals(Trigger.OnSessionFinished("s1"), form { copy(kind = TriggerKind.SESSION_FINISHED, watchSessionId = "s1") }.trigger())
    }

    @Test
    fun `每周一个星期几都没选，不让保存`() {
        assertIs<TriggerResult.Invalid>(form { copy(kind = TriggerKind.WEEKLY, weekdays = emptySet()) }.toTrigger(zone, now))
    }

    @Test
    fun `间隔：不是数字或小于 15 不让保存`() {
        assertEquals(Trigger.Interval(30), form { copy(kind = TriggerKind.INTERVAL, intervalText = " 30 ") }.trigger())
        assertIs<TriggerResult.Invalid>(form { copy(kind = TriggerKind.INTERVAL, intervalText = "abc") }.toTrigger(zone, now))
        assertIs<TriggerResult.Invalid>(form { copy(kind = TriggerKind.INTERVAL, intervalText = "10") }.toTrigger(zone, now))
    }

    @Test
    fun `没选 bot 或没写要做的事，先提示这两个`() {
        assertEquals("先选一个 bot。", form { copy(botId = null) }.problem(zone, now))
        assertEquals("写一下要做的事。", form { copy(prompt = "  ") }.problem(zone, now))
        assertNull(form().problem(zone, now))
    }

    @Test
    fun `标题没填取要做的事的开头`() {
        assertEquals("打开设置，点「显示」", form().effectiveTitle())
        assertEquals("吃药", form { copy(title = " 吃药 ") }.effectiveTitle())
        assertEquals("一二三四五六七八九十一二", form { copy(prompt = "一二三四五六七八九十一二三四五\n第二行") }.effectiveTitle())
    }

    @Test
    fun `从已有的自动任务还原表单，再换回触发条件是同一个`() {
        val triggers = listOf(
            Trigger.At(ZonedDateTime.of(2026, 12, 25, 9, 15, 0, 0, zone).toInstant().toEpochMilli()),
            Trigger.Daily(7, 5),
            Trigger.Weekly(setOf(2, 4), 18, 0),
            Trigger.Interval(120),
            Trigger.OnNotification("p", "k"),
            Trigger.OnSessionFinished("s"),
        )
        for (t in triggers) {
            val a = Automation("a", "b1", "标题", "做事", t, displayMode = DisplayMode.MAIN, enabled = false, createdAtMillis = 0, updatedAtMillis = 0)
            val f = AutomationForm.from(a, zone)
            assertEquals(t, (f.toTrigger(zone, 0) as TriggerResult.Valid).trigger)
            assertEquals(DisplayMode.MAIN, f.displayMode)
            assertEquals(false, f.enabled)
        }
    }

    @Test
    fun `新建：默认约一小时后的整点`() {
        val f = AutomationForm.fresh("b1", now, zone)
        assertEquals(LocalDate.of(2026, 12, 9), f.date)
        assertEquals(21, f.hour)
        assertEquals(0, f.minute)
    }
}
