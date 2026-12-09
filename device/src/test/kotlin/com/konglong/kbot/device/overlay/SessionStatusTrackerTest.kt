package com.konglong.kbot.device.overlay

import com.konglong.kbot.core.confirm.ConfirmationRequest
import com.konglong.kbot.core.confirm.SensitiveKind
import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.screen.DisplayOccupancy
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.session.SessionState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SessionStatusTrackerTest {
    private fun start(id: String) = KbotEvent.StateChanged(id, SessionState.IDLE, SessionState.RUNNING)

    @Test
    fun `开始运行后出现，结束后消失`() {
        val t = SessionStatusTracker()
        t.onEvent(start("a"))
        assertEquals(listOf("a"), t.statuses.value.map { it.sessionId })
        t.onEvent(KbotEvent.StateChanged("a", SessionState.RUNNING, SessionState.COMPLETED))
        assertTrue(t.statuses.value.isEmpty())
    }

    @Test
    fun `停止和失败也会消失`() {
        val t = SessionStatusTracker()
        t.onEvent(start("a")); t.onEvent(start("b"))
        t.onEvent(KbotEvent.StateChanged("a", SessionState.RUNNING, SessionState.IDLE))
        t.onEvent(KbotEvent.StateChanged("b", SessionState.RUNNING, SessionState.FAILED, "出错"))
        assertTrue(t.statuses.value.isEmpty())
    }

    @Test
    fun `进度和当前动作`() {
        val t = SessionStatusTracker()
        t.onEvent(start("a"))
        t.onEvent(KbotEvent.Progress("a", 3, 20, "读屏"))
        t.onEvent(KbotEvent.ToolStarted("a", "t1", "tap", "点击「设置」"))
        val s = t.statuses.value.single()
        assertEquals(3, s.step)
        assertEquals(20, s.maxSteps)
        assertEquals("点击「设置」", s.note)
    }

    @Test
    fun `没开始的 session 的进度事件被忽略`() {
        val t = SessionStatusTracker()
        t.onEvent(KbotEvent.Progress("ghost", 1, 5, "x"))
        assertTrue(t.statuses.value.isEmpty())
    }

    @Test
    fun `等确认状态跟着状态和确认事件走`() {
        val t = SessionStatusTracker()
        t.onEvent(start("a"))
        t.onEvent(KbotEvent.ConfirmationRequested(ConfirmationRequest("r", "a", SensitiveKind.PAYMENT, "付款")))
        assertTrue(t.statuses.value.single().awaitingConfirmation)
        t.onEvent(KbotEvent.ConfirmationResolved("a", "r", true))
        assertFalse(t.statuses.value.single().awaitingConfirmation)
        t.onEvent(KbotEvent.StateChanged("a", SessionState.RUNNING, SessionState.AWAITING_CONFIRMATION))
        assertTrue(t.statuses.value.single().awaitingConfirmation)
    }

    @Test
    fun `排队来自屏幕占用事件`() {
        val t = SessionStatusTracker()
        t.onEvent(start("a")); t.onEvent(start("b"))
        t.onEvent(KbotEvent.DisplayOccupancyChanged(mapOf(DisplayTarget.Main to DisplayOccupancy("a", listOf("b")))))
        assertEquals(listOf(false, true), t.statuses.value.map { it.queued })
        t.onEvent(KbotEvent.DisplayOccupancyChanged(mapOf(DisplayTarget.Main to DisplayOccupancy("b", emptyList()))))
        assertEquals(listOf(false, false), t.statuses.value.map { it.queued })
    }

    @Test
    fun `新 session 触发回调，标签可以稍后补上`() {
        val seen = mutableListOf<String>()
        val t = SessionStatusTracker { seen += it }
        t.onEvent(start("a"))
        t.onEvent(KbotEvent.Progress("a", 1, 5, "x"))
        assertEquals(listOf("a"), seen)
        t.setLabel("a", "小助手")
        assertEquals("小助手", t.statuses.value.single().label)
        t.setLabel("nobody", "x")
        assertEquals(1, t.statuses.value.size)
    }

    @Test
    fun `按开始先后排序`() {
        val t = SessionStatusTracker()
        t.onEvent(start("b")); t.onEvent(start("a"))
        assertEquals(listOf("b", "a"), t.statuses.value.map { it.sessionId })
    }
}
