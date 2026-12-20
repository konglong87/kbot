package com.konglong.kbot.core.live

import com.konglong.kbot.core.confirm.SensitiveKind
import com.konglong.kbot.core.screen.*
import com.konglong.kbot.core.tool.ToolRegistry
import com.konglong.kbot.core.tools.phone.PhoneTools
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class LiveTest {
    private val bounds = Bounds(100, 100, 160, 140)
    private val node = UiNode(7, null, "Switch", contentDescription = "深色主题", bounds = bounds, checkable = true, clickable = true)
    private val initial = ScreenSnapshot(DisplayTarget.Main, DarkTheme.PACKAGE, 200, 300, listOf(node), "", 0)
    private var screen = initial
    private var clicks = 0
    private val arbiter = FifoDisplayArbiter()
    private var mutate = true
    private var sensitive = false
    private val access = object : SettingsAccess {
        override val changes = kotlinx.coroutines.flow.MutableStateFlow(0L)
        override suspend fun read() = screen
        override suspend fun click(snapshot: ScreenSnapshot, node: UiNode, beforeDispatch: () -> Unit): ActionOutcome {
            beforeDispatch()
            clicks++
            if (mutate) screen = screen.copy(nodes = listOf(node.copy(checked = !node.checked)))
            return ActionOutcome(true)
        }
    }
    private val target = SettingsTarget(access, arbiter, ToolRegistry(PhoneTools.create(SensitivityClassifier { _, _ ->
        if (sensitive) Sensitivity(SensitiveKind.PERMISSION, "restricted") else null
    })))
    private fun TestScope.live() = LiveCoordinator(this, target, { testScheduler.currentTime })
    private fun LiveCoordinator.say(text: String) = accept(TurnRouter.route(text))

    @Test fun guideTracksOnlySameControlAndStopEndsObservation() = runTest {
        val live = LiveCoordinator(this, target, { currentTime }, screen = ScreenContextEngine(access.changes))
        fun change(vararg nodes: UiNode) {
            screen = initial.copy(nodes = nodes.toList())
            access.changes.value++
        }
        live.accept(LiveIntent.Guide)
        advanceTimeBy(200)
        assertEquals(bounds, live.state.value.mark)
        change()
        advanceTimeBy(200)
        assertNull(live.state.value.mark)
        assertNull(live.state.value.enabled)
        change(node.copy(resourceId = "another"))
        advanceTimeBy(200)
        assertNull(live.state.value.enabled)
        val moved = node.copy(bounds = Bounds(50, 60, 110, 100), checked = true)
        change(moved)
        advanceTimeBy(200)
        assertEquals(moved.bounds, live.state.value.mark)
        assertEquals(true, live.state.value.enabled)
        advanceTimeBy(LiveCoordinator.MARK_MS)
        change(node)
        advanceTimeBy(200)
        assertNull(live.state.value.mark)
        assertEquals(false, live.state.value.enabled)
        live.stop()
        change(moved)
        advanceUntilIdle()
        assertEquals(LivePhase.STOPPED, live.state.value.phase)
        assertEquals(0, clicks)
    }

    @Test fun observationDoesNotExtendAuthorityOrClickWhenTargetDisappears() = runTest {
        val live = LiveCoordinator(this, target, { currentTime }, screen = ScreenContextEngine(access.changes))
        live.accept(LiveIntent.Guide)
        advanceTimeBy(LiveCoordinator.ANCHOR_MS - 500)
        screen = initial.copy(nodes = listOf(node.copy(bounds = Bounds(5, 5, 15, 15))))
        access.changes.value++
        advanceTimeBy(501)
        assertNull(live.state.value.enabled)
        live.accept(LiveIntent.Set(true, true))
        advanceUntilIdle()
        assertEquals(0, clicks)
        assertEquals(LivePhase.FAILED, live.state.value.phase)
    }

    @Test fun finalOnlyGrammar() {
        for (text in listOf("小满，帮我打开深色模式！", "把深色主题打开", "开启暗色模式")) {
            assertEquals(LiveIntent.Set(true, false), TurnRouter.route(text))
        }
        for (text in listOf("把刚才那个关掉", "关闭它", "帮我关一下", "关掉那个")) {
            assertEquals(LiveIntent.Set(false, true), TurnRouter.route(text))
        }
        for (text in listOf("打开……不，别开", "不要关", "打开设置", "打开深色主题再发消息", "打开还是关闭", "别停，继续", "", "怎么开")) {
            assertFalse(TurnRouter.route(text) is LiveIntent.Set)
        }
    }

    @Test fun guideThenChangeThenIdempotent() = runTest {
        val live = live()
        live.say("深色主题在哪里？先别动")
        runCurrent()
        assertEquals(bounds, live.state.value.mark)
        assertEquals(0, clicks)
        live.say("那帮我开一下")
        runCurrent()
        assertEquals(LivePhase.PENDING, live.state.value.phase)
        live.say("进度")
        advanceUntilIdle()
        assertEquals(true, live.state.value.enabled)
        live.say("打开深色主题")
        advanceUntilIdle()
        assertEquals(1, clicks)
        live.say("关掉那个")
        advanceUntilIdle()
        assertEquals(2, clicks)
        assertEquals(false, live.state.value.enabled)
        assertNull(arbiter.occupancy.value[DisplayTarget.Main]?.holder)
    }

    @Test fun stopBeforeClickAndDiscardLateTurn() = runTest {
        val live = live()
        live.say("打开深色主题")
        advanceTimeBy(LiveCoordinator.GRACE_MS - 1)
        live.say("等等")
        advanceUntilIdle()
        assertEquals(LivePhase.STOPPED, live.state.value.phase)
        assertNull(live.state.value.mark)
        assertEquals(0, clicks)
    }

    @Test fun stopAfterDispatchDoesNotClaimUndo() = runTest {
        val live = live()
        live.say("打开深色主题")
        advanceTimeBy(LiveCoordinator.GRACE_MS + 1)
        assertEquals(1, clicks)
        live.stop()
        advanceUntilIdle()
        assertTrue("核实" in live.state.value.reply)
        assertNull(arbiter.occupancy.value[DisplayTarget.Main]?.holder)
    }

    @Test fun staleReferenceRejected() = runTest {
        val live = live()
        live.say("打开它")
        advanceUntilIdle()
        assertEquals(LivePhase.FAILED, live.state.value.phase)
        live.say("在哪")
        advanceTimeBy(LiveCoordinator.ANCHOR_MS + 1)
        live.say("帮我打开")
        advanceUntilIdle()
        assertEquals(0, clicks)
    }

    @Test fun rejectOtherScreenAmbiguityAndDisabledControl() {
        for (s in listOf(initial.copy(target = DisplayTarget.Virtual(2)), initial.copy(packageName = "other"),
            initial.copy(nodes = listOf(node, node.copy(id = 8))), initial.copy(nodes = listOf(node.copy(enabled = false))))) {
            assertNull(DarkTheme.node(s))
        }
    }

    @Test fun changeDuringGraceAndSensitiveActionFailClosed() = runTest {
        val live = live()
        live.say("打开深色主题")
        runCurrent()
        screen = initial.copy(nodes = listOf(node.copy(bounds = Bounds(1, 2, 4, 5))))
        advanceUntilIdle()
        sensitive = true
        live.say("打开深色主题")
        advanceUntilIdle()
        assertEquals(0, clicks)
        assertEquals(LivePhase.FAILED, live.state.value.phase)
    }

    @Test fun actionWithoutEvidenceIsNotSuccess() = runTest {
        mutate = false
        val live = live()
        live.say("打开深色主题")
        advanceUntilIdle()
        assertEquals(1, clicks)
        assertEquals(LivePhase.FAILED, live.state.value.phase)
    }

    @Test fun leaseTimeoutNeverStealsOrLeaksScreen() = runTest {
        val holder = arbiter.acquire(DisplayTarget.Main, "other")
        val live = live()
        live.say("打开深色主题")
        advanceUntilIdle()
        assertEquals(0, clicks)
        assertEquals("other", arbiter.occupancy.value[DisplayTarget.Main]?.holder)
        assertTrue(arbiter.occupancy.value[DisplayTarget.Main]!!.queue.isEmpty())
        holder.release()
    }
}
