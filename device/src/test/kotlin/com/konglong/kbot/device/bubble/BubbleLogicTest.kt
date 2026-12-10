package com.konglong.kbot.device.bubble

import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.session.SessionState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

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

    @Test
    fun `贴边时左右各留一道缝，躲开系统的返回手势区`() {
        val left = EdgeSnap.snap(100, 500, 150, 150, 1080, 60, 2300, gap = 36)
        assertEquals(EdgeSnap.Result(DockSide.LEFT, 36, 500), left)
        val right = EdgeSnap.snap(700, 500, 150, 150, 1080, 60, 2300, gap = 36)
        assertEquals(EdgeSnap.Result(DockSide.RIGHT, 894, 500), right)
    }

    @Test
    fun `拖动时球被限制在屏幕里`() {
        assertEquals(BallPoint(0, 60), EdgeSnap.clamp(-80, 10, 150, 150, 1080, 60, 2300))
        assertEquals(BallPoint(930, 2150), EdgeSnap.clamp(2000, 9000, 150, 150, 1080, 60, 2300))
        assertEquals(BallPoint(400, 800), EdgeSnap.clamp(400, 800, 150, 150, 1080, 60, 2300))
    }

    // ---- 拖动手势 ----

    @Test
    fun `没超过触摸阈值抬手是点击，球不动`() {
        val d = BallDrag(slop = 24)
        d.down(500f, 500f, 450, 480)
        assertFalse(d.move(510f, 505f))
        assertEquals(BallPoint(450, 480), d.position)
        assertEquals(BallDrag.End.TAP, d.up())
    }

    @Test
    fun `超过阈值开始拖，球跟着手指走，抬手是放下不是点击`() {
        val d = BallDrag(slop = 24)
        d.down(500f, 500f, 450, 480)
        assertTrue(d.move(300f, 600f))
        assertTrue(d.dragging)
        assertEquals(BallPoint(250, 580), d.position)
        // 拖回去、再往别处走，位置始终是「按下时的位置 + 手指总位移」
        assertTrue(d.move(520f, 500f))
        assertEquals(BallPoint(470, 480), d.position)
        assertEquals(BallDrag.End.DROP, d.up())
        assertFalse(d.dragging)
    }

    @Test
    fun `一次大跳就到位，不需要中间的移动事件`() {
        val d = BallDrag(slop = 24)
        d.down(900f, 800f, 850, 780)
        assertTrue(d.move(100f, 200f))
        assertEquals(BallPoint(50, 180), d.position)
    }

    @Test
    fun `拖到一半被系统取消（返回手势）按已拖到的位置收尾，没拖就什么都不做`() {
        val d = BallDrag(slop = 24)
        d.down(500f, 500f, 450, 480)
        d.move(300f, 500f)
        assertEquals(BallDrag.End.DROP, d.cancel())
        assertEquals(BallDrag.End.NONE, d.up())

        d.down(500f, 500f, 450, 480)
        assertEquals(BallDrag.End.NONE, d.cancel())
    }

    @Test
    fun `没按下就收到移动或抬起，当没发生`() {
        val d = BallDrag(slop = 24)
        assertFalse(d.move(10f, 10f))
        assertEquals(BallDrag.End.NONE, d.up())
    }

    // ---- 面板让位 ----

    @Test
    fun `只有在动手的任务算忙，等确认和已结束的不算`() {
        assertFalse(PanelPolicy.busy(listOf(session("a", SessionState.AWAITING_CONFIRMATION), session("b", SessionState.COMPLETED))))
        assertTrue(PanelPolicy.busy(listOf(session("a", SessionState.COMPLETED), session("b", SessionState.RUNNING))))
    }

    @Test
    fun `后台虚拟屏上在跑的任务不算忙`() {
        val virtual = session("v", SessionState.RUNNING).copy(usesMainScreen = false)
        assertFalse(PanelPolicy.busy(listOf(virtual)))
        assertTrue(PanelPolicy.busy(listOf(virtual, session("m", SessionState.RUNNING))))
    }

    @Test
    fun `面板展开时任务刚开始动手就自动收起，已经在动手的不重复收`() {
        assertTrue(PanelPolicy.shouldAutoCollapse(wasBusy = false, busy = true, expanded = true, typing = false, justSent = false))
        assertFalse(PanelPolicy.shouldAutoCollapse(wasBusy = true, busy = true, expanded = true, typing = false, justSent = false))
        assertFalse(PanelPolicy.shouldAutoCollapse(wasBusy = false, busy = true, expanded = false, typing = false, justSent = false))
        assertFalse(PanelPolicy.shouldAutoCollapse(wasBusy = false, busy = false, expanded = true, typing = false, justSent = true))
    }

    @Test
    fun `用户正在打字时别人的任务动手不打断，刚按发送就收`() {
        assertFalse(PanelPolicy.shouldAutoCollapse(wasBusy = false, busy = true, expanded = true, typing = true, justSent = false))
        assertTrue(PanelPolicy.shouldAutoCollapse(wasBusy = true, busy = true, expanded = true, typing = true, justSent = true))
    }

    @Test
    fun `任务动手时面板贴顶并压矮列表`() {
        assertTrue(PanelPolicy.atTop(true))
        assertFalse(PanelPolicy.atTop(false))
        assertEquals(480, PanelPolicy.listMaxHeight(2400, busy = true))
        assertEquals(960, PanelPolicy.listMaxHeight(2400, busy = false))
    }

    @Test
    fun `面板的屏幕范围：底部居中或顶部居中，点在里面才算盖住`() {
        val bottom = PanelPolicy.expandedRect(1080, 2400, 900, 600, offsetY = 30, atTop = false, topInset = 80)
        assertEquals(listOf(90, 1770, 990, 2370), bottom.toList())
        val top = PanelPolicy.expandedRect(1080, 2400, 900, 600, offsetY = 30, atTop = true, topInset = 80)
        assertEquals(listOf(90, 110, 990, 710), top.toList())
        assertTrue(PanelPolicy.covers(bottom, 500, 2000))
        assertFalse(PanelPolicy.covers(bottom, 500, 1700))
        assertFalse(PanelPolicy.covers(bottom, 990, 2000))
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
