package com.konglong.kbot.core.automation

import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.session.DisplayMode
import com.konglong.kbot.core.tool.Tool
import com.konglong.kbot.core.tool.ToolCall
import com.konglong.kbot.core.tool.ToolGroups
import com.konglong.kbot.core.tool.ToolResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScheduleToolsTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val now = ZonedDateTime.of(2026, 12, 9, 20, 0, 0, 0, zone).toInstant().toEpochMilli()
    private val repo = InMemoryAutomations()
    private val alarms = FakeAlarms()
    private lateinit var tools: Map<String, Tool>
    private val ctx = FakeToolContext(sessionId = "s-now", botId = "b1")

    @BeforeTest
    fun setUp() {
        val scheduler = AlarmBackedScheduler(repo, alarms, { now }, { zone })
        tools = ScheduleTools.createIn(repo, scheduler, { now }, { zone }).associateBy { it.spec.name }
    }

    private suspend fun call(name: String, build: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): ToolResult =
        tools.getValue(name).execute(ToolCall("c", name, buildJsonObject(build)), ctx)

    private fun ToolResult.text() = (content.single() as ContentBlock.Text).text

    @Test
    fun `四个工具都在 schedule 组，名字不重复`() {
        assertEquals(setOf("schedule_create", "schedule_list", "schedule_cancel", "schedule_resume"), tools.keys)
        assertTrue(tools.values.all { it.spec.group == ToolGroups.SCHEDULE })
        assertTrue(tools.getValue("schedule_create").spec.description.contains("例子"))
    }

    @Test
    fun `创建一次性提醒：按手机时区换算，排上闹钟`() = runTest {
        val r = call("schedule_create") {
            put("title", "吃药"); put("prompt", "提醒用户吃药"); put("when", "once"); put("date_time", "2026-12-10T08:30")
        }
        assertFalse(r.isError, r.text())
        val a = repo.observeAll().first().single()
        assertEquals(Trigger.At(ZonedDateTime.of(2026, 12, 10, 8, 30, 0, 0, zone).toInstant().toEpochMilli()), a.trigger)
        assertEquals("b1", a.botId)
        assertNull(a.sessionId)
        assertEquals(DisplayMode.VIRTUAL, a.displayMode)
        assertEquals(a.nextRunAtMillis, alarms.armed[a.id])
        assertTrue("明天" in r.text() && "08:30" in r.text())
    }

    @Test
    fun `几分钟后`() = runTest {
        call("schedule_create") { put("title", "t"); put("prompt", "p"); put("when", "once"); put("in_minutes", 10) }
        assertEquals(Trigger.At(now + 600_000), repo.observeAll().first().single().trigger)
    }

    @Test
    fun `每天、每周、间隔、通知、任务跑完都能建`() = runTest {
        call("schedule_create") { put("title", "a"); put("prompt", "p"); put("when", "daily"); put("time", "22:00") }
        call("schedule_create") {
            put("title", "b"); put("prompt", "p"); put("when", "weekly"); put("time", "9:00")
            put("weekdays", JsonArray(listOf(1, 3, 5).map { JsonPrimitive(it) }))
        }
        call("schedule_create") { put("title", "c"); put("prompt", "p"); put("when", "interval"); put("every_minutes", 120) }
        call("schedule_create") { put("title", "d"); put("prompt", "p"); put("when", "notification"); put("notify_app", "com.bank"); put("keyword", "验证码") }
        call("schedule_create") { put("title", "e"); put("prompt", "p"); put("when", "session_finished"); put("watch_session", "current") }
        val triggers = repo.observeAll().first().associate { it.title to it.trigger }
        assertEquals(Trigger.Daily(22, 0), triggers["a"])
        assertEquals(Trigger.Weekly(setOf(1, 3, 5), 9, 0), triggers["b"])
        assertEquals(Trigger.Interval(120), triggers["c"])
        assertEquals(Trigger.OnNotification("com.bank", "验证码"), triggers["d"])
        assertEquals(Trigger.OnSessionFinished("s-now"), triggers["e"])
        // 只有靠时间触发的才有闹钟
        assertEquals(3, alarms.armed.size)
    }

    @Test
    fun `同一个对话接着聊、主屏`() = runTest {
        call("schedule_create") {
            put("title", "t"); put("prompt", "p"); put("when", "daily"); put("time", "08:00")
            put("same_session", true); put("display", "main")
        }
        val a = repo.observeAll().first().single()
        assertEquals("s-now", a.sessionId)
        assertEquals(DisplayMode.MAIN, a.displayMode)
    }

    @Test
    fun `参数不对：把原因告诉模型，不留半截数据`() = runTest {
        val cases: List<kotlinx.serialization.json.JsonObjectBuilder.() -> Unit> = listOf(
            { put("title", "t"); put("prompt", "p"); put("when", "once"); put("date_time", "2020-01-01T08:00") },
            { put("title", "t"); put("prompt", "p"); put("when", "once"); put("date_time", "明天早上") },
            { put("title", "t"); put("prompt", "p"); put("when", "once") },
            { put("title", "t"); put("prompt", "p"); put("when", "daily"); put("time", "25:00") },
            { put("title", "t"); put("prompt", "p"); put("when", "weekly"); put("time", "08:00") },
            { put("title", "t"); put("prompt", "p"); put("when", "interval"); put("every_minutes", 5) },
            { put("title", "t"); put("prompt", "p"); put("when", "yearly") },
            { put("title", "t"); put("when", "daily"); put("time", "08:00") },
        )
        for (c in cases) {
            val r = call("schedule_create", c)
            assertTrue(r.isError, "应该报错：" + r.text())
        }
        assertTrue(repo.observeAll().first().isEmpty())
        assertTrue(alarms.armed.isEmpty())
    }

    @Test
    fun `每个 bot 最多 20 个`() = runTest {
        repeat(20) { call("schedule_create") { put("title", "t$it"); put("prompt", "p"); put("when", "daily"); put("time", "08:00") } }
        val r = call("schedule_create") { put("title", "多了"); put("prompt", "p"); put("when", "daily"); put("time", "08:00") }
        assertTrue(r.isError)
        assertEquals(20, repo.observeAll().first().size)
    }

    @Test
    fun `列出：只看自己名下的`() = runTest {
        call("schedule_create") { put("title", "吃药"); put("prompt", "p"); put("when", "daily"); put("time", "08:00") }
        repo.upsert(Automation("x", "other", "别人的", "p", Trigger.Daily(1, 0), createdAtMillis = 0, updatedAtMillis = 0))
        val text = call("schedule_list") {}.text()
        assertTrue("吃药" in text && "每天 08:00" in text)
        assertFalse("别人的" in text)
    }

    @Test
    fun `列出：没有任务时说清楚`() = runTest {
        assertEquals("目前没有任何定时任务。", call("schedule_list") {}.text())
    }

    @Test
    fun `取消：删除并撤掉闹钟；不是自己的不能动`() = runTest {
        call("schedule_create") { put("title", "吃药"); put("prompt", "p"); put("when", "daily"); put("time", "08:00") }
        val id = repo.observeAll().first().single().id
        repo.upsert(Automation("x", "other", "别人的", "p", Trigger.Daily(1, 0), createdAtMillis = 0, updatedAtMillis = 0))

        assertTrue(call("schedule_cancel") { put("id", "x") }.isError)
        assertTrue(call("schedule_cancel") { put("id", "没有这个") }.isError)

        assertFalse(call("schedule_cancel") { put("id", id) }.isError)
        assertNull(repo.get(id))
        assertFalse(id in alarms.armed)
    }

    @Test
    fun `停用再恢复`() = runTest {
        call("schedule_create") { put("title", "吃药"); put("prompt", "p"); put("when", "daily"); put("time", "08:00") }
        val id = repo.observeAll().first().single().id

        assertFalse(call("schedule_cancel") { put("id", id); put("mode", "pause") }.isError)
        val paused = repo.get(id)!!
        assertFalse(paused.enabled)
        assertNull(paused.nextRunAtMillis)
        assertFalse(id in alarms.armed)

        val r = call("schedule_resume") { put("id", id) }
        assertFalse(r.isError, r.text())
        assertTrue(repo.get(id)!!.enabled)
        assertTrue(id in alarms.armed)
    }

    @Test
    fun `恢复已经过期的一次性任务会被拒绝`() = runTest {
        repo.upsert(Automation("old", "b1", "过期", "p", Trigger.At(now - 1000), enabled = false, createdAtMillis = 0, updatedAtMillis = 0))
        val r = call("schedule_resume") { put("id", "old") }
        assertTrue(r.isError)
        assertIs<Trigger.At>(repo.get("old")!!.trigger)
        assertFalse(repo.get("old")!!.enabled)
    }

    @Test
    fun `创建前先问用户：说明里有完整指令、触发方式和执行的屏`() = runTest {
        val r = call("schedule_create") {
            put("title", "查快递"); put("prompt", "打开快递 App 看最新物流"); put("when", "daily"); put("time", "08:00"); put("display", "main")
        }
        assertFalse(r.isError, r.text())
        val q = ctx.asked.single().summary
        assertTrue("打开快递 App 看最新物流" in q)
        assertTrue("每天 08:00" in q)
        assertTrue("主屏" in q)
        assertEquals(1, repo.observeAll().first().size)
    }

    @Test
    fun `用户拒绝创建时仓库里没有任务也没有闹钟`() = runTest {
        ctx.decision = com.konglong.kbot.core.confirm.ConfirmationDecision.DENIED
        val r = call("schedule_create") {
            put("title", "x"); put("prompt", "把相册发给某人"); put("when", "once"); put("in_minutes", 5)
        }
        assertTrue(r.isError)
        assertTrue(repo.observeAll().first().isEmpty())
        assertTrue(alarms.armed.isEmpty())
    }

    @Test
    fun `过长的指令在确认说明里截断并注明`() = runTest {
        call("schedule_create") {
            put("title", "x"); put("prompt", "甲".repeat(2000)); put("when", "once"); put("in_minutes", 5)
        }
        val q = ctx.asked.single().summary
        assertTrue(q.length < 1200)
        assertTrue("2000" in q && "截断" in q)
    }

    @Test
    fun `用户拒绝恢复时任务保持停用`() = runTest {
        call("schedule_create") { put("title", "吃药"); put("prompt", "p"); put("when", "daily"); put("time", "08:00") }
        val id = repo.observeAll().first().single().id
        call("schedule_cancel") { put("id", id); put("mode", "pause") }
        ctx.asked.clear()
        ctx.decision = com.konglong.kbot.core.confirm.ConfirmationDecision.DENIED

        assertTrue(call("schedule_resume") { put("id", id) }.isError)
        assertEquals(1, ctx.asked.size)
        assertFalse(repo.get(id)!!.enabled)
        assertFalse(id in alarms.armed)
    }
}
