package com.konglong.kbot.ui.chat

import com.konglong.kbot.core.confirm.ConfirmationDecision
import com.konglong.kbot.core.confirm.ConfirmationRequest
import com.konglong.kbot.core.confirm.SensitiveKind
import com.konglong.kbot.core.event.FlowEventBus
import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.session.DisplayMode
import com.konglong.kbot.core.session.SessionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelTest {
    @BeforeTest fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @AfterTest fun tearDown() = Dispatchers.resetMain()

    private val sessions = FakeSessions()
    private val messages = FakeMessages()
    private val bots = FakeBots()
    private val events = FlowEventBus()
    private val runtime = FakeRuntime()

    private fun vm() = ChatViewModel(SID, sessions, messages, bots, events, runtime)
    private fun kotlinx.coroutines.test.TestScope.watch(vm: ChatViewModel) = vm.state.also { it.launchIn(backgroundScope) }

    private val request = ConfirmationRequest("r1", SID, SensitiveKind.PAYMENT, "要付款 10 元")

    @Test
    fun `空 session 显示 bot 开场白，有消息后不再显示`() = runTest(UnconfinedTestDispatcher()) {
        val vm = vm(); val state = watch(vm)
        assertEquals("你好呀", state.value.greeting)
        assertEquals("小助", state.value.bot?.name)
        messages.add(ChatMessage.user("hi"))
        assertNull(state.value.greeting)
        assertEquals(1, state.value.items.size)
    }

    @Test
    fun `流式文字累加，助手消息落库后清空`() = runTest(UnconfinedTestDispatcher()) {
        val vm = vm(); val state = watch(vm)
        events.emit(KbotEvent.TextDelta(SID, "你"))
        events.emit(KbotEvent.TextDelta(SID, "好"))
        assertEquals("你好", state.value.streamingText)

        events.emit(KbotEvent.MessageAppended(SID, ChatMessage.user("别的")))
        assertEquals("你好", state.value.streamingText) // 用户消息不清
        events.emit(KbotEvent.MessageAppended(SID, ChatMessage.assistant("你好")))
        assertEquals("", state.value.streamingText)
    }

    @Test
    fun `别的 session 的事件不影响本页`() = runTest(UnconfinedTestDispatcher()) {
        val vm = vm(); val state = watch(vm)
        events.emit(KbotEvent.TextDelta("other", "x"))
        assertEquals("", state.value.streamingText)
    }

    @Test
    fun `运行结束或被停止时流式文字清空`() = runTest(UnconfinedTestDispatcher()) {
        val vm = vm(); val state = watch(vm)
        events.emit(KbotEvent.TextDelta(SID, "半截"))
        events.emit(KbotEvent.StateChanged(SID, SessionState.RUNNING, SessionState.IDLE))
        assertEquals("", state.value.streamingText)
    }

    @Test
    fun `发送：成功后清空输入和图片`() = runTest(UnconfinedTestDispatcher()) {
        val vm = vm(); val state = watch(vm)
        val img = ContentBlock.Image("image/jpeg", "AAAA")
        vm.onInputChange("  帮我看看  ")
        vm.addImages(listOf(img))
        vm.send()
        assertEquals("帮我看看", runtime.sent.single().text)
        assertEquals(listOf(img), runtime.sent.single().images)
        assertEquals("", vm.input)
        assertTrue(state.value.draftImages.isEmpty())
    }

    @Test
    fun `发送：正在运行时保留输入并提示`() = runTest(UnconfinedTestDispatcher()) {
        val vm = vm(); val state = watch(vm)
        runtime.accept = false
        vm.onInputChange("再来一句")
        vm.send()
        assertEquals("再来一句", vm.input)
        assertEquals(ChatNotice.ALREADY_RUNNING, state.value.notice)
        vm.dismissNotice()
        assertNull(state.value.notice)
    }

    @Test
    fun `发送：运行时抛异常也只是提示，不崩`() = runTest(UnconfinedTestDispatcher()) {
        val vm = vm(); val state = watch(vm)
        runtime.throwOnSend = true
        vm.onInputChange("x")
        vm.send()
        assertEquals(ChatNotice.SEND_FAILED, state.value.notice)
        assertEquals("x", vm.input)
    }

    @Test
    fun `空输入且没图片不发送；只有图片可以发`() = runTest(UnconfinedTestDispatcher()) {
        val vm = vm()
        vm.onInputChange("   ")
        vm.send()
        assertTrue(runtime.sent.isEmpty())
        vm.addImages(listOf(ContentBlock.Image("image/jpeg", "AAAA")))
        vm.send()
        assertEquals(1, runtime.sent.size)
    }

    @Test
    fun `图片最多 4 张，超出提示；删除按下标`() = runTest(UnconfinedTestDispatcher()) {
        val vm = vm(); val state = watch(vm)
        val imgs = (1..6).map { ContentBlock.Image("image/jpeg", "img$it") }
        vm.addImages(imgs)
        assertEquals(4, state.value.draftImages.size)
        assertEquals(ChatNotice.IMAGE_LIMIT, state.value.notice)
        vm.removeImage(0)
        assertEquals(listOf("img2", "img3", "img4"), state.value.draftImages.map { it.base64 })
        vm.addImages(emptyList(), failed = 1)
        assertEquals(ChatNotice.IMAGE_FAILED, state.value.notice)
    }

    @Test
    fun `确认请求：显示、同意后清掉并回传`() = runTest(UnconfinedTestDispatcher()) {
        val vm = vm(); val state = watch(vm)
        sessions.current.value = testSession(SessionState.AWAITING_CONFIRMATION)
        events.emit(KbotEvent.ConfirmationRequested(request))
        assertEquals(request, state.value.pendingConfirmation)
        assertFalse(state.value.confirmationLost)

        vm.resolveConfirmation(true)
        assertEquals(listOf("r1" to ConfirmationDecision.APPROVED), runtime.resolved)
        assertNull(state.value.pendingConfirmation)
    }

    @Test
    fun `确认请求：拒绝；在别处被处理（悬浮条等）后本页也清掉`() = runTest(UnconfinedTestDispatcher()) {
        val vm = vm(); val state = watch(vm)
        events.emit(KbotEvent.ConfirmationRequested(request))
        events.emit(KbotEvent.ConfirmationResolved(SID, "r1", approved = true))
        assertNull(state.value.pendingConfirmation)

        events.emit(KbotEvent.ConfirmationRequested(request))
        vm.resolveConfirmation(false)
        assertEquals(ConfirmationDecision.DENIED, runtime.resolved.last().second)
    }

    @Test
    fun `页面不在时发生的请求被记住，重新进入仍能看到`() = runTest(UnconfinedTestDispatcher()) {
        val vm = vm() // 不订阅 state，模拟页面不在前台
        events.emit(KbotEvent.ConfirmationRequested(request))
        val state = watch(vm)
        assertEquals(request, state.value.pendingConfirmation)
    }

    @Test
    fun `等你确认但没见过请求时标记为丢失`() = runTest(UnconfinedTestDispatcher()) {
        sessions.current.value = testSession(SessionState.AWAITING_CONFIRMATION)
        val state = watch(vm())
        assertTrue(state.value.confirmationLost)
    }

    @Test
    fun `状态离开等你确认时待确认请求清掉`() = runTest(UnconfinedTestDispatcher()) {
        val vm = vm(); val state = watch(vm)
        events.emit(KbotEvent.ConfirmationRequested(request))
        events.emit(KbotEvent.StateChanged(SID, SessionState.AWAITING_CONFIRMATION, SessionState.IDLE))
        assertNull(state.value.pendingConfirmation)
    }

    @Test
    fun `失败时显示错误并能一键继续`() = runTest(UnconfinedTestDispatcher()) {
        sessions.current.value = testSession(SessionState.FAILED, "已达到步数上限")
        val vm = vm(); val state = watch(vm)
        assertTrue(state.value.showStopped)
        assertEquals("已达到步数上限", state.value.lastError)
        vm.continueRun()
        assertEquals("继续", runtime.sent.single().text)
    }

    @Test
    fun `运行中不显示错误条；用户手动停下且没有原因也不显示`() = runTest(UnconfinedTestDispatcher()) {
        sessions.current.value = testSession(SessionState.RUNNING, "旧错误")
        val state = watch(vm())
        assertFalse(state.value.showStopped)
        sessions.current.value = testSession(SessionState.IDLE, null)
        assertFalse(state.value.showStopped)
    }

    @Test
    fun `停止直接转给运行时`() = runTest(UnconfinedTestDispatcher()) {
        vm().stop()
        assertEquals(listOf(SID), runtime.stopped)
    }

    @Test
    fun `切换显示模式：空闲时改 session，运行中忽略`() = runTest(UnconfinedTestDispatcher()) {
        val vm = vm(); val state = watch(vm)
        vm.setDisplayMode(DisplayMode.VIRTUAL)
        assertEquals(DisplayMode.VIRTUAL, state.value.session?.displayMode)

        sessions.current.value = testSession(SessionState.RUNNING, mode = DisplayMode.VIRTUAL)
        vm.setDisplayMode(DisplayMode.MAIN)
        assertEquals(DisplayMode.VIRTUAL, sessions.current.value?.displayMode)
    }

    @Test
    fun `工具事件的摘要进入列表项`() = runTest(UnconfinedTestDispatcher()) {
        val vm = vm(); val state = watch(vm)
        events.emit(KbotEvent.ToolStarted(SID, "t1", "tap", "点击「发送」"))
        messages.add(ChatMessage(com.konglong.kbot.core.model.Role.ASSISTANT, listOf(
            ContentBlock.ToolUse("t1", "tap", kotlinx.serialization.json.JsonObject(emptyMap())),
        )))
        val group = state.value.items.single() as ChatItem.ToolGroup
        assertEquals("点击「发送」", group.steps.single().summary)
    }
}
