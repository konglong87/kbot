package com.konglong.kbot.core.automation

import com.konglong.kbot.core.confirm.ConfirmationRequest
import com.konglong.kbot.core.confirm.SensitiveKind
import com.konglong.kbot.core.event.FlowEventBus
import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.core.testsupport.InMemoryBots
import com.konglong.kbot.core.testsupport.InMemorySessions
import com.konglong.kbot.core.testsupport.testBot
import kotlinx.coroutines.test.runTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProactiveNotifierTest {
    private class Sink : NoticeSink {
        val shown = mutableListOf<ProactiveNotice>()
        val dismissed = mutableListOf<String>()
        override fun show(notice: ProactiveNotice) { shown += notice }
        override fun dismissConfirmation(sessionId: String, confirmationId: String) { dismissed += confirmationId }
    }

    private val sink = Sink()
    private val bots = InMemoryBots()
    private val sessions = InMemorySessions()
    private var foreground = false
    private var now = 0L
    private lateinit var notifier: ProactiveNotifier
    private lateinit var sid: String

    @BeforeTest
    fun setUp() = runTest {
        bots.upsert(testBot("b1"))
        sid = sessions.create("b1", "查快递").id
        notifier = ProactiveNotifier(FlowEventBus(), sessions, bots, sink, { foreground }, { now })
    }

    private fun done() = KbotEvent.StateChanged(sid, SessionState.RUNNING, SessionState.COMPLETED)

    @Test
    fun `不在前台时跑完：发通知，带 bot 名和结果摘要`() = runTest {
        sessions.update(sessions.get(sid)!!.copy(lastPreview = "快递明天到"))
        notifier.handle(done())
        val n = sink.shown.single()
        assertEquals(NoticeKind.COMPLETED, n.kind)
        assertEquals("小可 办完了", n.title)
        assertEquals("快递明天到", n.body)
        assertEquals(sid, n.sessionId)
        assertNull(n.confirmationId)
    }

    @Test
    fun `失败：带原因`() = runTest {
        sessions.setState(sid, SessionState.FAILED, "没有联网")
        notifier.handle(KbotEvent.StateChanged(sid, SessionState.RUNNING, SessionState.FAILED, "没有联网"))
        assertEquals("没有联网", sink.shown.single().body)
        assertEquals(NoticeKind.FAILED, sink.shown.single().kind)
    }

    @Test
    fun `在前台不打扰；用户主动停止也不发`() = runTest {
        foreground = true
        notifier.handle(done())
        foreground = false
        notifier.handle(KbotEvent.StateChanged(sid, SessionState.RUNNING, SessionState.IDLE))
        assertTrue(sink.shown.isEmpty())
    }

    @Test
    fun `等你确认：带确认 id，说明要做什么`() = runTest {
        val req = ConfirmationRequest("r1", sid, SensitiveKind.PAYMENT, "要付款 20 元")
        notifier.handle(KbotEvent.ConfirmationRequested(req))
        val n = sink.shown.single()
        assertEquals(NoticeKind.NEEDS_CONFIRMATION, n.kind)
        assertEquals("r1", n.confirmationId)
        assertEquals("要付款 20 元", n.body)
        notifier.handle(KbotEvent.ConfirmationResolved(sid, "r1", true))
        assertEquals(listOf("r1"), sink.dismissed)
    }

    @Test
    fun `同一个 session 短时间重复的结果通知被去重`() = runTest {
        notifier.handle(done())
        now = 10_000
        notifier.handle(done())
        assertEquals(1, sink.shown.size)
        now = 40_000
        notifier.handle(done())
        assertEquals(2, sink.shown.size)
    }

    @Test
    fun `结果通知有总量上限，等你确认的不受限`() = runTest {
        val l = NoticeLimiter(sameKeyGapMillis = 0, windowMillis = 60_000, maxResultsPerWindow = 2)
        fun n(i: Int) = ProactiveNotice(NoticeKind.COMPLETED, "s$i", "t", "b")
        assertTrue(l.allow(n(1), 0))
        assertTrue(l.allow(n(2), 1))
        assertTrue(!l.allow(n(3), 2))
        assertTrue(l.allow(ProactiveNotice(NoticeKind.NEEDS_CONFIRMATION, "s9", "t", "b", confirmationId = "c"), 3))
        assertTrue(l.allow(n(4), 70_000))
    }
}
