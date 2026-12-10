package com.konglong.kbot.ui.dashboard

import com.konglong.kbot.core.confirm.ConfirmationDecision
import com.konglong.kbot.core.confirm.ConfirmationRequest
import com.konglong.kbot.core.confirm.SensitiveKind
import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.screen.DisplayOccupancy
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.ui.chat.FakeBots
import com.konglong.kbot.ui.chat.FakeRuntime
import com.konglong.kbot.ui.chat.FakeSessions
import com.konglong.kbot.ui.chat.SID
import com.konglong.kbot.ui.chat.testSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class DashboardViewModelTest {
    @BeforeTest fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @AfterTest fun tearDown() = Dispatchers.resetMain()

    private val sessions = FakeSessions(testSession(SessionState.RUNNING))
    private val tracker = LiveSessionTracker()
    private val runtime = FakeRuntime()
    private val occupancy = MutableStateFlow<Map<DisplayTarget, DisplayOccupancy>>(emptyMap())
    private val request = ConfirmationRequest("r1", SID, SensitiveKind.PAYMENT, "要付款")

    private fun vm() = DashboardViewModel(sessions, FakeBots(), tracker, occupancy, runtime, capture = { null }, clock = { 0L })

    @Test
    fun `合成看板：在跑的 session 带上实时进度和主屏占用`() = runTest(UnconfinedTestDispatcher()) {
        val vm = vm()
        vm.state.also { it.launchIn(backgroundScope) }

        tracker.onEvent(KbotEvent.StateChanged(SID, SessionState.IDLE, SessionState.RUNNING))
        tracker.onEvent(KbotEvent.Progress(SID, 2, 20, "读屏"))
        occupancy.value = mapOf(DisplayTarget.Main to DisplayOccupancy(SID, emptyList()))

        val board = vm.state.value!!
        assertEquals(1, board.running.size)
        assertEquals(2, board.running[0].live?.step)
        assertEquals(SID, board.mainHolder?.session?.id)
        assertEquals("小助", board.running[0].bot?.name)
    }

    @Test
    fun `同意和拒绝带上追踪到的请求 id，没有请求时不动作`() = runTest(UnconfinedTestDispatcher()) {
        val vm = vm()
        vm.resolve(SID, true)
        assertEquals(0, runtime.resolved.size)

        tracker.onEvent(KbotEvent.StateChanged(SID, SessionState.IDLE, SessionState.RUNNING))
        tracker.onEvent(KbotEvent.ConfirmationRequested(request))
        vm.resolve(SID, true)
        vm.resolve(SID, false)
        assertEquals(listOf("r1" to ConfirmationDecision.APPROVED, "r1" to ConfirmationDecision.DENIED), runtime.resolved)
    }

    @Test
    fun `停止转给运行时`() = runTest(UnconfinedTestDispatcher()) {
        vm().stop(SID)
        assertEquals(listOf(SID), runtime.stopped)
    }
}
