package com.konglong.kbot.bubble

import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.confirm.ConfirmationRequest
import com.konglong.kbot.core.confirm.SensitiveKind
import com.konglong.kbot.core.session.Session
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.ui.dashboard.LiveInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BubbleSessionPlannerTest {
    private val now = 10_000_000L
    private val bots = listOf(BotConfig("b1", "小满", Avatar.Emoji("🙂", 0xFF2196F3), "", createdAtMillis = 0, updatedAtMillis = 0))

    private fun s(
        id: String,
        state: SessionState,
        updated: Long = now,
        created: Long = 0,
        preview: String = "",
        error: String? = null,
        archived: Boolean = false,
    ) = Session(id, "b1", "任务 $id", state, lastPreview = preview, lastError = error, archived = archived, createdAtMillis = created, updatedAtMillis = updated)

    private fun plan(sessions: List<Session>, live: Map<String, LiveInfo> = emptyMap()) = BubbleSessionPlanner.build(sessions, bots, live, now)

    @Test
    fun `等确认的排最前，然后是运行中，最后是最近结束的`() {
        val list = plan(
            listOf(
                s("done", SessionState.COMPLETED, preview = "好了"),
                s("run", SessionState.RUNNING),
                s("wait", SessionState.AWAITING_CONFIRMATION),
            ),
        )
        assertEquals(listOf("wait", "run", "done"), list.map { it.sessionId })
        assertEquals("小满", list[0].botName)
    }

    @Test
    fun `结束的只留最近的几个，超过时间窗口或已归档的不出现`() {
        val finished = (1..5).map { s("f$it", SessionState.COMPLETED, updated = now - it, preview = "x") }
        val list = plan(
            finished + listOf(
                s("old", SessionState.COMPLETED, updated = now - BubbleSessionPlanner.RECENT_MILLIS - 1, preview = "x"),
                s("arch", SessionState.COMPLETED, preview = "x", archived = true),
            ),
        )
        assertEquals(listOf("f1", "f2", "f3"), list.map { it.sessionId })
    }

    @Test
    fun `停下的空 session 不列，说过话的停下的 session 可以接着聊`() {
        val list = plan(listOf(s("empty", SessionState.IDLE), s("stopped", SessionState.IDLE, preview = "做到一半")))
        assertEquals(listOf("stopped"), list.map { it.sessionId })
    }

    @Test
    fun `一句话备注：运行中用实时的，失败用错误原因，其余用最近消息`() {
        val list = plan(
            listOf(
                s("run", SessionState.RUNNING, preview = "旧的"),
                s("fail", SessionState.FAILED, updated = now - 1, preview = "p", error = "步数用完了"),
                s("ok", SessionState.COMPLETED, updated = now - 2, preview = "搞定"),
            ),
            live = mapOf("run" to LiveInfo(step = 1, maxSteps = 5, note = "点击「显示」")),
        )
        val note = list.associate { it.sessionId to it.note }
        assertEquals("点击「显示」", note["run"])
        assertEquals("步数用完了", note["fail"])
        assertEquals("搞定", note["ok"])
    }

    @Test
    fun `待确认的请求 id 和说明只给等确认的 session`() {
        val req = ConfirmationRequest("r9", "wait", SensitiveKind.SEND_MESSAGE, "要发送消息")
        val list = plan(
            listOf(s("wait", SessionState.AWAITING_CONFIRMATION), s("run", SessionState.RUNNING)),
            live = mapOf("wait" to LiveInfo(confirmation = req), "run" to LiveInfo(confirmation = req)),
        )
        val byId = list.associateBy { it.sessionId }
        assertEquals("r9", byId.getValue("wait").pendingConfirmationId)
        assertEquals("要发送消息", byId.getValue("wait").pendingConfirmation)
        assertNull(byId.getValue("run").pendingConfirmationId)
    }
}
