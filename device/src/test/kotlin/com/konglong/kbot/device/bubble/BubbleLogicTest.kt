package com.konglong.kbot.device.bubble

import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.session.SessionState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BubbleLogicTest {
    private val avatar = Avatar.Emoji("🙂", 0xFF2196F3)
    private fun session(id: String, state: SessionState) = BubbleSession(id, "小满", avatar, "标题 $id", state, "")
    private val botA = BubbleBot("a", "小满", avatar)
    private val botB = BubbleBot("b", "小乐", avatar)

    // ---- 球上的汇总 ----

    @Test
    fun `没有任务时球上不显示数字`() {
        val s = BubbleSummary.of(listOf(session("1", SessionState.COMPLETED), session("2", SessionState.IDLE)))
        assertEquals(0, s.active)
        assertEquals("", s.badge)
        assertEquals(false, s.needsAttention)
    }

    @Test
    fun `在跑几个就显示几，超过 9 显示 9+`() {
        assertEquals("2", BubbleSummary.of(List(2) { session("$it", SessionState.RUNNING) }).badge)
        assertEquals("9+", BubbleSummary.of(List(10) { session("$it", SessionState.RUNNING) }).badge)
    }

    @Test
    fun `有任务等确认时显示感叹号并要求注意，计入活跃数`() {
        val s = BubbleSummary.of(listOf(session("1", SessionState.RUNNING), session("2", SessionState.AWAITING_CONFIRMATION)))
        assertEquals("!", s.badge)
        assertEquals(true, s.needsAttention)
        assertEquals(2, s.active)
    }

    // ---- 贴边 ----

    @Test
    fun `松手时在屏幕左半边就贴左，右半边贴右`() {
        val left = EdgeSnap.snap(left = 100, top = 500, width = 150, height = 150, screenWidth = 1080, minY = 60, maxY = 2300)
        assertEquals(EdgeSnap.Result(DockSide.LEFT, 0, 500), left)
        val right = EdgeSnap.snap(left = 700, top = 500, width = 150, height = 150, screenWidth = 1080, minY = 60, maxY = 2300)
        assertEquals(EdgeSnap.Result(DockSide.RIGHT, 930, 500), right)
    }

    @Test
    fun `竖直方向被限制在可用范围内`() {
        val top = EdgeSnap.snap(0, -50, 150, 150, 1080, minY = 60, maxY = 2300)
        assertEquals(60, top.y)
        val bottom = EdgeSnap.snap(0, 5000, 150, 150, 1080, minY = 60, maxY = 2300)
        assertEquals(2150, bottom.y)
    }

    @Test
    fun `贴右时说明条变宽，球仍贴在右边缘`() {
        val r = EdgeSnap.snap(left = 500, top = 300, width = 600, height = 150, screenWidth = 1080, minY = 0, maxY = 2000)
        assertEquals(DockSide.RIGHT, r.side)
        assertEquals(480, r.x)
    }

    // ---- 发送对象 ----

    @Test
    fun `可选项先是没在跑的对话，再是每个 bot 的新对话，在跑的不能接着聊`() {
        val sessions = listOf(
            session("run", SessionState.RUNNING),
            session("w", SessionState.AWAITING_CONFIRMATION),
            session("done1", SessionState.COMPLETED),
            session("done2", SessionState.FAILED),
        )
        val keys = BubbleTargets.options(sessions, listOf(botA, botB)).map { it.key }
        assertEquals(listOf("s:done1", "s:done2", "b:a", "b:b"), keys)
    }

    @Test
    fun `接着聊的候选最多三个`() {
        val sessions = List(6) { session("d$it", SessionState.COMPLETED) }
        assertEquals(3, BubbleTargets.options(sessions, emptyList()).size)
    }

    @Test
    fun `选中的还在就沿用，没了退回第一个，没有可选项返回 null`() {
        val options = BubbleTargets.options(listOf(session("d", SessionState.COMPLETED)), listOf(botA))
        assertEquals("b:a", BubbleTargets.resolve(options, "b:a")?.key)
        assertEquals("s:d", BubbleTargets.resolve(options, "s:gone")?.key)
        assertEquals("s:d", BubbleTargets.resolve(options, null)?.key)
        assertNull(BubbleTargets.resolve(emptyList(), "x"))
    }

    @Test
    fun `点一下换下一个，到头转回第一个`() {
        val options = BubbleTargets.options(listOf(session("d", SessionState.COMPLETED)), listOf(botA, botB))
        val first = options[0]
        val second = BubbleTargets.next(options, first)
        val third = BubbleTargets.next(options, second)
        assertEquals(listOf("b:a", "b:b"), listOf(second?.key, third?.key))
        assertEquals("s:d", BubbleTargets.next(options, third)?.key)
        assertNull(BubbleTargets.next(emptyList(), null))
    }
}
