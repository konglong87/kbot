package com.konglong.kbot.core.automation

import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.session.DisplayMode
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.core.testsupport.InMemoryBots
import com.konglong.kbot.core.testsupport.InMemorySessions
import com.konglong.kbot.core.testsupport.testBot
import kotlinx.coroutines.test.runTest
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AutomationEngineTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private var now = ZonedDateTime.of(2026, 12, 9, 8, 0, 0, 0, zone).toInstant().toEpochMilli()
    private val repo = InMemoryAutomations()
    private val alarms = FakeAlarms()
    private val bots = InMemoryBots()
    private val sessions = InMemorySessions()
    private val runtime = FakeRuntime()
    private lateinit var scheduler: AlarmBackedScheduler
    private lateinit var engine: AutomationEngine

    @BeforeTest
    fun setUp() = runTest {
        bots.upsert(testBot("b1"))
        scheduler = AlarmBackedScheduler(repo, alarms, { now }, { zone })
        engine = AutomationEngine(repo, bots, sessions, scheduler, { runtime }, "kbot.pkg", { now }, { zone })
    }

    private fun auto(
        id: String = "a1",
        trigger: Trigger,
        sessionId: String? = null,
        next: Long? = null,
        botId: String = "b1",
    ) = Automation(id, botId, "吃药提醒", "提醒用户吃药", trigger, sessionId, DisplayMode.VIRTUAL, true, null, next, 0, 0)

    @Test
    fun `闹钟响了：新建 session 发出带说明的 prompt，更新 lastRun 并排下一次`() = runTest {
        val daily = auto(trigger = Trigger.Daily(8, 0), next = now)
        repo.upsert(daily)
        engine.onAlarm("a1")

        assertEquals(1, runtime.sent.size)
        val (sid, text) = runtime.sent.single()
        val s = sessions.get(sid)!!
        assertEquals("吃药提醒", s.title)
        assertEquals(DisplayMode.VIRTUAL, s.displayMode)
        assertTrue("自动任务" in text && "到点了" in text && "提醒用户吃药" in text)
        val after = repo.get("a1")!!
        assertEquals(now, after.lastRunAtMillis)
        assertEquals(ZonedDateTime.of(2026, 12, 10, 8, 0, 0, 0, zone).toInstant().toEpochMilli(), after.nextRunAtMillis)
        assertEquals(after.nextRunAtMillis, alarms.armed["a1"])
    }

    @Test
    fun `一次性任务跑完就停用，不再排期`() = runTest {
        repo.upsert(auto(trigger = Trigger.At(now), next = now))
        engine.onAlarm("a1")
        val after = repo.get("a1")!!
        assertFalse(after.enabled)
        assertNull(after.nextRunAtMillis)
        assertTrue(alarms.armed.isEmpty())
    }

    @Test
    fun `已停用或已删除的任务，过期闹钟被忽略`() = runTest {
        repo.upsert(auto(trigger = Trigger.Daily(8, 0)).copy(enabled = false))
        engine.onAlarm("a1")
        engine.onAlarm("nope")
        assertTrue(runtime.sent.isEmpty())
    }

    @Test
    fun `指定了 session 就发到同一个 session，忙着时改开新的`() = runTest {
        val s = sessions.create("b1", "老对话")
        repo.upsert(auto(trigger = Trigger.Daily(8, 0), sessionId = s.id, next = now))
        engine.onAlarm("a1")
        assertEquals(s.id, runtime.sent.single().first)

        runtime.busy += s.id
        repo.upsert(repo.get("a1")!!.copy(nextRunAtMillis = now))
        engine.onAlarm("a1")
        assertEquals(2, runtime.sent.size)
        assertTrue(runtime.sent.last().first != s.id)
    }

    @Test
    fun `bot 没了就不发，也不会抛异常`() = runTest {
        repo.upsert(auto(trigger = Trigger.Daily(8, 0), botId = "gone"))
        engine.onAlarm("a1")
        assertTrue(runtime.sent.isEmpty())
        assertNull(repo.get("a1")!!.lastRunAtMillis)
    }

    @Test
    fun `通知：包名和关键词都对才触发，不相关的通知不读内容`() = runTest {
        repo.upsert(auto(id = "n1", trigger = Trigger.OnNotification("com.bank", "验证码")))
        var reads = 0
        engine.onNotification("com.other", "别的") { reads++; "验证码 1234" }
        assertEquals(0, reads)
        assertTrue(runtime.sent.isEmpty())

        engine.onNotification("com.bank", "银行") { reads++; "今日天气" }
        assertEquals(1, reads)
        assertTrue(runtime.sent.isEmpty())

        now += 120_000
        engine.onNotification("com.bank", "银行") { reads++; "您的验证码 1234" }
        val text = runtime.sent.single().second
        assertTrue("银行" in text && "验证码 1234" in text)
    }

    @Test
    fun `通知：没有关键词的规则从不读通知内容`() = runTest {
        repo.upsert(auto(id = "n1", trigger = Trigger.OnNotification("com.im", null)))
        var reads = 0
        engine.onNotification("com.im", "聊天") { reads++; "秘密内容" }
        assertEquals(0, reads)
        assertEquals(1, runtime.sent.size)
        assertFalse("秘密内容" in runtime.sent.single().second)
    }

    @Test
    fun `通知：自己的通知不触发，一分钟内重复的被节流`() = runTest {
        repo.upsert(auto(id = "n1", trigger = Trigger.OnNotification()))
        engine.onNotification("kbot.pkg", "kbot") { "" }
        assertTrue(runtime.sent.isEmpty())
        engine.onNotification("com.a", "A") { "" }
        engine.onNotification("com.a", "A") { "" }
        assertEquals(1, runtime.sent.size)
        now += 61_000
        engine.onNotification("com.a", "A") { "" }
        assertEquals(2, runtime.sent.size)
    }

    private fun finished(sessionId: String) =
        KbotEvent.StateChanged(sessionId, SessionState.RUNNING, SessionState.COMPLETED)

    @Test
    fun `任务跑完：同一个 bot 的任意 session 跑完都触发，别的 bot 不触发`() = runTest {
        bots.upsert(testBot("b2"))
        repo.upsert(auto(trigger = Trigger.OnSessionFinished()))
        val mine = sessions.create("b1", "查快递")
        val other = sessions.create("b2", "闲聊")
        engine.onStateChanged(finished(other.id))
        assertTrue(runtime.sent.isEmpty())
        engine.onStateChanged(finished(mine.id))
        assertEquals(1, runtime.sent.size)
        assertTrue("查快递" in runtime.sent.single().second)
    }

    @Test
    fun `任务跑完：只有 COMPLETED 才触发，失败和停止不触发`() = runTest {
        repo.upsert(auto(trigger = Trigger.OnSessionFinished()))
        val s = sessions.create("b1", "x")
        engine.onStateChanged(KbotEvent.StateChanged(s.id, SessionState.RUNNING, SessionState.FAILED))
        engine.onStateChanged(KbotEvent.StateChanged(s.id, SessionState.RUNNING, SessionState.IDLE))
        assertTrue(runtime.sent.isEmpty())
    }

    @Test
    fun `任务跑完：指定 session 时只看那一个`() = runTest {
        val watched = sessions.create("b1", "被盯着的")
        val other = sessions.create("b1", "别的")
        repo.upsert(auto(trigger = Trigger.OnSessionFinished(watched.id)))
        engine.onStateChanged(finished(other.id))
        assertTrue(runtime.sent.isEmpty())
        engine.onStateChanged(finished(watched.id))
        assertEquals(1, runtime.sent.size)
    }

    @Test
    fun `防循环：自动任务自己产生的 session 跑完，不会再触发自己`() = runTest {
        repo.upsert(auto(trigger = Trigger.OnSessionFinished()))
        val user = sessions.create("b1", "用户的任务")
        engine.onStateChanged(finished(user.id))
        val spawned = runtime.sent.single().first

        now += 60_000
        engine.onStateChanged(finished(spawned))
        assertEquals(1, runtime.sent.size)
    }

    @Test
    fun `防循环：两个自动任务互相接力，最多 3 层`() = runTest {
        repo.upsert(auto(id = "A", trigger = Trigger.OnSessionFinished()))
        repo.upsert(auto(id = "B", trigger = Trigger.OnSessionFinished()))
        val user = sessions.create("b1", "起点")
        engine.onStateChanged(finished(user.id))
        // A、B 都被起点触发（第 1 层）；之后每一层只有「不是自己产生的」那个能接力
        var guard = 0
        var cursor = 0
        while (cursor < runtime.sent.size && guard++ < 50) {
            now += 60_000
            engine.onStateChanged(finished(runtime.sent[cursor].first))
            cursor++
        }
        assertTrue(runtime.sent.size < 20, "接力必须停下来，实际发了 ${runtime.sent.size} 次")
    }

    @Test
    fun `恢复：错过不久的补跑，错过太久的直接排下一次，没到点的重新排`() = runTest {
        val d = ZonedDateTime.of(2026, 12, 9, 7, 50, 0, 0, zone).toInstant().toEpochMilli()
        repo.upsert(auto(id = "recent", trigger = Trigger.Daily(7, 50), next = d))
        val old = ZonedDateTime.of(2026, 12, 8, 20, 0, 0, 0, zone).toInstant().toEpochMilli()
        repo.upsert(auto(id = "old", trigger = Trigger.Daily(20, 0), next = old))
        repo.upsert(auto(id = "future", trigger = Trigger.Daily(21, 0), next = now + 3_600_000))
        repo.upsert(auto(id = "listen", trigger = Trigger.OnNotification()))

        engine.restore()

        assertEquals(1, runtime.sent.size)
        assertEquals(setOf("recent", "old", "future"), alarms.armed.keys)
        assertNotNull(repo.get("recent")!!.lastRunAtMillis)
        assertNull(repo.get("old")!!.lastRunAtMillis)
        assertTrue(alarms.armed.getValue("old") > now)
    }

    @Test
    fun `现在试一下：不改排期`() = runTest {
        repo.upsert(auto(trigger = Trigger.Daily(8, 0), next = now + 1000))
        assertTrue(engine.runNow("a1"))
        assertEquals(now + 1000, repo.get("a1")!!.nextRunAtMillis)
    }

    @Test
    fun `启动恢复和闹钟同时补同一次，只跑一遍`() = runTest {
        repo.upsert(auto(trigger = Trigger.Daily(8, 0), next = now))
        engine.restore()
        engine.onAlarm("a1")
        assertEquals(1, runtime.sent.size)
    }

    @Test
    fun `闹钟早于排期很多时不跑（下次时间还远）`() = runTest {
        repo.upsert(auto(trigger = Trigger.Daily(21, 0), next = now + 3_600_000))
        engine.onAlarm("a1")
        assertTrue(runtime.sent.isEmpty())
    }

    @Test
    fun `间隔任务反复恢复排期，下次时间不会被一直往后推`() = runTest {
        val first = now + 20 * 60_000L
        repo.upsert(auto(trigger = Trigger.Interval(30), next = first))
        now += 5 * 60_000L
        engine.restore()
        now += 5 * 60_000L
        engine.restore()
        assertEquals(first, repo.get("a1")!!.nextRunAtMillis)
        assertEquals(first, alarms.armed["a1"])
    }
}
