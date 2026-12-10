package com.konglong.kbot.core.automation

import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutomationPromptTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val now = ZonedDateTime.of(2026, 12, 9, 8, 0, 0, 0, zone).toInstant().toEpochMilli()
    private val a = Automation("a", "b", "查快递", "  打开设置，点「显示」 ", Trigger.Daily(8, 0), createdAtMillis = 0, updatedAtMillis = 0)

    @Test
    fun `第一行是用户写的要做的事，并注明是自动任务`() {
        val text = AutomationPrompt.build(a, FireCause.Time(now), now, zone)
        assertEquals("【自动任务】打开设置，点「显示」", text.lines().first())
        assertTrue("不一定在手机旁" in text)
    }

    @Test
    fun `三种触发原因都写清楚`() {
        assertTrue("到点了，今天 周三 08:00" in AutomationPrompt.build(a, FireCause.Time(now), now, zone))
        val n = AutomationPrompt.build(a, FireCause.Notification("银行", "验证码 1234"), now, zone)
        assertTrue("《银行》的通知：验证码 1234" in n)
        assertTrue("《银行》的通知。" in AutomationPrompt.build(a, FireCause.Notification("银行", null), now, zone))
        assertTrue("任务《整理照片》刚刚跑完了" in AutomationPrompt.build(a, FireCause.SessionFinished("整理照片"), now, zone))
    }

    @Test
    fun `括号说明里不出现直角引号，不干扰要做的事里的引用`() {
        val text = AutomationPrompt.build(a, FireCause.SessionFinished("整理照片"), now, zone)
        val tail = text.substringAfter("\n\n")
        assertFalse('「' in tail || '」' in tail)
    }
}
