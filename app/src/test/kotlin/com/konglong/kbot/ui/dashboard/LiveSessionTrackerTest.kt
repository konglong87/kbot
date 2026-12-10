package com.konglong.kbot.ui.dashboard

import com.konglong.kbot.core.confirm.ConfirmationRequest
import com.konglong.kbot.core.confirm.SensitiveKind
import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.screen.DisplayOccupancy
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.session.SessionState.AWAITING_CONFIRMATION
import com.konglong.kbot.core.session.SessionState.IDLE
import com.konglong.kbot.core.session.SessionState.RUNNING
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LiveSessionTrackerTest {
    private val t = LiveSessionTracker()
    private val request = ConfirmationRequest("r1", "a", SensitiveKind.PAYMENT, "要付款 10 元")

    @Test
    fun `进度和工具说明折进实时信息，工具说明只覆盖备注`() {
        t.onEvent(KbotEvent.StateChanged("a", IDLE, RUNNING))
        t.onEvent(KbotEvent.Progress("a", 2, 20, "读屏"))
        t.onEvent(KbotEvent.ToolStarted("a", "u1", "tap", "点击「显示」"))
        val info = t.live.value.getValue("a")
        assertEquals(2, info.step)
        assertEquals(20, info.maxSteps)
        assertEquals("点击「显示」", info.note)
    }

    @Test
    fun `进度里备注为空时保留上一句`() {
        t.onEvent(KbotEvent.StateChanged("a", IDLE, RUNNING))
        t.onEvent(KbotEvent.Progress("a", 1, 20, "读屏"))
        t.onEvent(KbotEvent.Progress("a", 2, 20, ""))
        assertEquals("读屏", t.live.value.getValue("a").note)
        assertEquals(2, t.live.value.getValue("a").step)
    }

    @Test
    fun `确认请求被记下，回答或状态回到运行后清掉，步数保留`() {
        t.onEvent(KbotEvent.StateChanged("a", IDLE, RUNNING))
        t.onEvent(KbotEvent.Progress("a", 3, 20, "x"))
        t.onEvent(KbotEvent.StateChanged("a", RUNNING, AWAITING_CONFIRMATION))
        t.onEvent(KbotEvent.ConfirmationRequested(request))
        assertEquals("r1", t.live.value.getValue("a").confirmation?.id)

        t.onEvent(KbotEvent.ConfirmationResolved("a", "r1", true))
        t.onEvent(KbotEvent.StateChanged("a", AWAITING_CONFIRMATION, RUNNING))
        val info = t.live.value.getValue("a")
        assertNull(info.confirmation)
        assertEquals(3, info.step)
    }

    @Test
    fun `结束后移除，再开始一轮进度从零算`() {
        t.onEvent(KbotEvent.StateChanged("a", IDLE, RUNNING))
        t.onEvent(KbotEvent.Progress("a", 5, 20, "x"))
        t.onEvent(KbotEvent.StateChanged("a", RUNNING, IDLE))
        assertTrue("a" !in t.live.value)

        t.onEvent(KbotEvent.StateChanged("a", IDLE, RUNNING))
        assertEquals(0, t.live.value.getValue("a").step)
    }

    @Test
    fun `漏了开始事件时进度事件也能补出条目`() {
        t.onEvent(KbotEvent.Progress("b", 1, 10, "读屏"))
        assertEquals(1, t.live.value.getValue("b").step)
    }

    @Test
    fun `无关事件不改变状态`() {
        t.onEvent(KbotEvent.StateChanged("a", IDLE, RUNNING))
        val before = t.live.value
        t.onEvent(KbotEvent.TextDelta("a", "你"))
        assertTrue(before === t.live.value)
    }

    @Test
    fun `排队位置按屏幕占用里的顺序算`() {
        val occ = mapOf<DisplayTarget, DisplayOccupancy>(DisplayTarget.Main to DisplayOccupancy("a", listOf("b", "c")))
        assertEquals(0, LiveSessionTracker.queuePosition(occ, "b"))
        assertEquals(1, LiveSessionTracker.queuePosition(occ, "c"))
        assertNull(LiveSessionTracker.queuePosition(occ, "a"))
    }
}
