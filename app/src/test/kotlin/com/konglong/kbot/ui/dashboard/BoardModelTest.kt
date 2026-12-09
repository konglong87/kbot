package com.konglong.kbot.ui.dashboard

import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.screen.DisplayOccupancy
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.session.DisplayMode
import com.konglong.kbot.core.session.Session
import com.konglong.kbot.core.session.SessionState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BoardModelTest {
    private val now = 10_000_000L
    private val bots = listOf(BotConfig("b1", "小满", Avatar.Emoji("🙂", 0xFF2196F3), "", createdAtMillis = 0, updatedAtMillis = 0))

    private fun session(
        id: String,
        state: SessionState,
        updated: Long = now,
        created: Long = 0,
        mode: DisplayMode = DisplayMode.MAIN,
        archived: Boolean = false,
    ) = Session(id, "b1", "任务 $id", state, mode, archived = archived, createdAtMillis = created, updatedAtMillis = updated)

    private fun build(
        sessions: List<Session>,
        live: Map<String, LiveInfo> = emptyMap(),
        occupancy: Map<DisplayTarget, DisplayOccupancy> = emptyMap(),
        displayOf: (String) -> DisplayTarget? = { null },
    ) = BoardModel.build(sessions, bots, live, occupancy, displayOf, now)

    @Test
    fun `分成等确认、进行中、刚结束三栏，空闲和已归档的不出现`() {
        val board = build(
            listOf(
                session("run", SessionState.RUNNING),
                session("wait", SessionState.AWAITING_CONFIRMATION),
                session("done", SessionState.COMPLETED),
                session("idle", SessionState.IDLE),
                session("old", SessionState.COMPLETED, updated = now - BoardModel.RECENT_MILLIS - 1),
                session("arch", SessionState.RUNNING, archived = true),
            ),
        )
        assertEquals(listOf("wait"), board.awaiting.map { it.session.id })
        assertEquals(listOf("run"), board.running.map { it.session.id })
        assertEquals(listOf("done"), board.recent.map { it.session.id })
        assertEquals(2, board.activeCount)
    }

    @Test
    fun `进行中的按创建时间新的在前，刚结束的按结束时间新的在前且有上限`() {
        val running = listOf(session("r1", SessionState.RUNNING, created = 1), session("r2", SessionState.RUNNING, created = 2))
        val finished = (1..BoardModel.MAX_RECENT + 2).map { session("f$it", SessionState.FAILED, updated = now - it) }
        val board = build(running + finished)
        assertEquals(listOf("r2", "r1"), board.running.map { it.session.id })
        assertEquals(BoardModel.MAX_RECENT, board.recent.size)
        assertEquals("f1", board.recent.first().session.id)
    }

    @Test
    fun `虚拟屏以运行时给的屏为准，还没建好时按 session 的模式显示`() {
        val board = build(
            listOf(
                session("v", SessionState.RUNNING, mode = DisplayMode.VIRTUAL),
                session("pending", SessionState.RUNNING, mode = DisplayMode.VIRTUAL),
                session("m", SessionState.RUNNING),
            ),
            displayOf = { if (it == "v") DisplayTarget.Virtual(7) else null },
        )
        val byId = (board.running).associateBy { it.session.id }
        assertEquals(CardScreen.Virtual(7), byId.getValue("v").screen)
        assertEquals(CardScreen.Virtual(null), byId.getValue("pending").screen)
        assertEquals(CardScreen.Main, byId.getValue("m").screen)
        assertEquals(listOf("v" to 7), board.thumbnailTargets)
    }

    @Test
    fun `主屏占用方和排队情况落到卡片上`() {
        val occ = mapOf<DisplayTarget, DisplayOccupancy>(DisplayTarget.Main to DisplayOccupancy("a", listOf("b", "c")))
        val board = build(
            listOf(session("a", SessionState.RUNNING, created = 3), session("b", SessionState.RUNNING, created = 2), session("c", SessionState.RUNNING, created = 1)),
            occupancy = occ,
        )
        assertEquals("a", board.mainHolder?.session?.id)
        assertEquals(listOf("b", "c"), board.mainQueue.map { it.session.id })
        val byId = board.running.associateBy { it.session.id }
        assertTrue(byId.getValue("a").holdsMain)
        assertNull(byId.getValue("a").queuePosition)
        assertEquals(0, byId.getValue("b").queuePosition)
        assertEquals(1, byId.getValue("c").queuePosition)
    }

    @Test
    fun `实时信息只挂在运行中的卡片上，缺失时给空信息`() {
        val live = mapOf("run" to LiveInfo(step = 3, maxSteps = 20, note = "点击"))
        val board = build(listOf(session("run", SessionState.RUNNING), session("other", SessionState.RUNNING), session("done", SessionState.COMPLETED)), live)
        val byId = (board.running + board.recent).associateBy { it.session.id }
        assertEquals(3, byId.getValue("run").live?.step)
        assertEquals(0, byId.getValue("other").live?.step)
        assertNull(byId.getValue("done").live)
    }

    @Test
    fun `空数据是空看板`() {
        assertTrue(build(emptyList()).isEmpty)
    }
}
