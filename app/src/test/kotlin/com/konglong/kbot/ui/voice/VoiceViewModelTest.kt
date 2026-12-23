package com.konglong.kbot.ui.voice

import com.konglong.kbot.core.confirm.ConfirmationDecision
import com.konglong.kbot.core.confirm.ConfirmationRequest
import com.konglong.kbot.core.confirm.SensitiveKind
import com.konglong.kbot.core.event.FlowEventBus
import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.model.Role
import kotlinx.serialization.json.JsonObject
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.session.SessionRuntime
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.core.session.UserTurn
import com.konglong.kbot.ui.chat.FakeBots
import com.konglong.kbot.ui.chat.FakeSessions
import com.konglong.kbot.ui.chat.SID
import com.konglong.kbot.ui.chat.testSession
import com.konglong.kbot.voice.ListenState
import com.konglong.kbot.voice.LocalSpeech
import com.konglong.kbot.voice.TapAction
import com.konglong.kbot.voice.VoiceEngine
import com.konglong.kbot.voice.VoicePhase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 假的语音引擎：听写结果由测试按顺序给，朗读可以被测试卡住。 */
private class FakeVoice : VoiceEngine {
    override val listenState = MutableStateFlow<ListenState>(ListenState.Idle)
    override val speaking = MutableStateFlow(false)
    var available = true
    val scripted = Channel<String?>(Channel.UNLIMITED)
    var listenCalls = 0
    val spoken = mutableListOf<String>()
    var stopCalls = 0
    var released = 0
    /** 非空时，朗读会卡住直到测试放行或被 [stopSpeaking] 打断。 */
    var speakGate: CompletableDeferred<Unit>? = null
    var errorOnNull: String? = null

    override suspend fun listenOnce(): String? {
        listenCalls++
        val heard = scripted.receive()
        if (heard == null && errorOnNull != null) listenState.value = ListenState.Error(errorOnNull!!)
        return heard
    }

    override suspend fun speak(text: String) {
        spoken += text
        speakGate?.await()
    }

    override fun stopSpeaking() {
        stopCalls++
        speakGate?.complete(Unit)
    }

    override fun recognitionAvailable() = available
    override fun release() { released++ }
}

/** 真机上的引擎还能只在本机识别；[onDevice] 表示这台手机支不支持。 */
private class FakeLocalVoice(private val onDevice: Boolean, base: FakeVoice = FakeVoice()) : LocalSpeech, VoiceEngine by base {
    override fun onDeviceAvailable() = onDevice
    override fun wiredOutput() = false
    override suspend fun listenLocal(onSpeech: () -> Unit): String? = awaitCancellation()
}

/** 收到话就把 session 置为运行中，和真实运行时的行为一致。 */
private class FakeRun(private val sessions: FakeSessions) : SessionRuntime {
    val sent = mutableListOf<String>()
    val stopped = mutableListOf<String>()
    val resolved = mutableListOf<Pair<String, ConfirmationDecision>>()
    var accept = true

    override suspend fun send(sessionId: String, turn: UserTurn): Boolean {
        if (!accept) return false
        sent += turn.text
        sessions.setState(sessionId, SessionState.RUNNING)
        return true
    }

    override fun stop(sessionId: String) { stopped += sessionId; sessions.current.value = sessions.current.value?.copy(state = SessionState.IDLE) }
    override fun resolveConfirmation(requestId: String, decision: ConfirmationDecision) { resolved += requestId to decision }
    override fun displayOf(sessionId: String): DisplayTarget? = null
}

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @BeforeTest fun setUp() = Dispatchers.setMain(dispatcher)
    @AfterTest fun tearDown() = Dispatchers.resetMain()

    private val voice = FakeVoice()
    private val sessions = FakeSessions(testSession(SessionState.IDLE))
    private val runtime = FakeRun(sessions)
    private val events = FlowEventBus()
    private val request = ConfirmationRequest("r1", SID, SensitiveKind.SEND_MESSAGE, "给张三发消息")
    private val texts = VoiceTexts(confirmPrompt = { "确认：$it" }, failed = { "失败：${it ?: "未知"}" })

    private fun vm() = VoiceViewModel(SID, voice, sessions, FakeBots(), events, runtime, texts)

    private fun TestScope.started(granted: Boolean = true): VoiceViewModel {
        val vm = vm()
        vm.state.launchIn(backgroundScope)
        vm.setMicPermission(granted)
        vm.attach()
        advanceUntilIdle()
        return vm
    }

    private fun assistant(text: String) = KbotEvent.MessageAppended(SID, ChatMessage.assistant(text))

    @Test
    fun `不支持本机识别的手机默认用系统识别，支持的默认只在本机`() = runTest(dispatcher) {
        for (onDevice in listOf(false, true)) {
            val vm = VoiceViewModel(SID, FakeLocalVoice(onDevice), sessions, FakeBots(), events, runtime, texts)
            vm.state.launchIn(backgroundScope)
            vm.setMicPermission(true)
            advanceUntilIdle()
            assertEquals(onDevice, vm.state.value.localOnly)
            assertTrue(vm.state.value.phase != VoicePhase.UNAVAILABLE, "onDevice=$onDevice")
        }
    }

    @Test
    fun `说一句发出去，回复念完再接着听`() = runTest(dispatcher) {
        val vm = started()
        assertEquals(1, voice.listenCalls)
        assertEquals(VoicePhase.LISTENING, vm.state.value.phase)

        voice.scripted.send("帮我看看天气")
        advanceUntilIdle()
        assertEquals(listOf("帮我看看天气"), runtime.sent)
        assertEquals("帮我看看天气", vm.state.value.heard)
        assertEquals(1, voice.listenCalls) // 还在运行，不听

        // 回复到达时被卡住的朗读
        voice.speakGate = CompletableDeferred()
        events.emit(assistant("今天**晴**。"))
        advanceUntilIdle()
        assertEquals(listOf("今天**晴**。"), voice.spoken)
        sessions.setState(SID, SessionState.COMPLETED)
        advanceUntilIdle()
        assertEquals(VoicePhase.SPEAKING, vm.state.value.phase)
        assertEquals(1, voice.listenCalls) // 还没念完，不听

        voice.speakGate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(2, voice.listenCalls)
        assertEquals(VoicePhase.LISTENING, vm.state.value.phase)
    }

    @Test
    fun `流式文字显示在回复里，落库后用最终文字`() = runTest(dispatcher) {
        val vm = started()
        voice.scripted.send("嗨")
        advanceUntilIdle()
        events.emit(KbotEvent.TextDelta(SID, "你"))
        events.emit(KbotEvent.TextDelta(SID, "好"))
        advanceUntilIdle()
        assertEquals("你好", vm.state.value.reply)
        events.emit(assistant("你好呀"))
        advanceUntilIdle()
        assertEquals("你好呀", vm.state.value.reply)
    }

    @Test
    fun `点一下打断朗读，再点才停止运行`() = runTest(dispatcher) {
        val vm = started()
        voice.scripted.send("讲个故事")
        advanceUntilIdle()
        voice.speakGate = CompletableDeferred()
        events.emit(assistant("从前有座山。"))
        events.emit(assistant("山里有座庙。"))
        advanceUntilIdle()
        assertEquals(VoicePhase.SPEAKING, vm.state.value.phase)

        assertEquals(TapAction.INTERRUPT_SPEECH, vm.onAvatarTap())
        advanceUntilIdle()
        assertTrue(voice.stopCalls > 0)
        assertEquals(listOf("从前有座山。"), voice.spoken) // 排队的第二段被丢掉
        assertEquals(VoicePhase.THINKING, vm.state.value.phase) // session 还在跑

        assertEquals(TapAction.STOP_RUN, vm.onAvatarTap())
        assertEquals(listOf(SID), runtime.stopped)
        advanceUntilIdle()
        assertEquals(VoicePhase.LISTENING, vm.state.value.phase) // 停下后回到听
    }

    @Test
    fun `操作手机时显示第几步，结束后清掉`() = runTest(dispatcher) {
        val vm = started()
        voice.scripted.send("打开设置")
        advanceUntilIdle()
        events.emit(KbotEvent.Progress(SID, 3, 20, "点击「设置」"))
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(VoicePhase.WORKING, s.phase)
        assertEquals(3, s.step)
        assertEquals(20, s.maxSteps)
        assertEquals("点击「设置」", s.stepNote)

        events.emit(KbotEvent.StateChanged(SID, SessionState.RUNNING, SessionState.COMPLETED))
        sessions.setState(SID, SessionState.COMPLETED)
        advanceUntilIdle()
        assertEquals(null, vm.state.value.step)
    }

    private fun narration(text: String, id: String) = KbotEvent.MessageAppended(
        SID,
        ChatMessage(Role.ASSISTANT, listOf(ContentBlock.Text(text), ContentBlock.ToolUse(id, "phone_tap", JsonObject(emptyMap())))),
    )

    @Test
    fun `操作手机途中的旁白只显示不念，只念最终回复`() = runTest(dispatcher) {
        val vm = started()
        voice.scripted.send("帮我打开设置看看电量")
        advanceUntilIdle()

        events.emit(narration("我先打开设置", "t1"))
        events.emit(KbotEvent.Progress(SID, 1, 20, "打开设置"))
        advanceUntilIdle()
        assertEquals("我先打开设置", vm.state.value.reply) // 屏幕上能看到
        events.emit(narration("再点进电池", "t2"))
        advanceUntilIdle()
        assertEquals(emptyList(), voice.spoken)

        events.emit(assistant("电量还剩 80%。"))
        sessions.setState(SID, SessionState.COMPLETED)
        advanceUntilIdle()
        assertEquals(listOf("电量还剩 80%。"), voice.spoken)
        // 念完回到听
        assertEquals(2, voice.listenCalls)
    }

    @Test
    fun `只有工具调用没有文字的消息不念也不报错`() = runTest(dispatcher) {
        started()
        voice.scripted.send("点一下")
        advanceUntilIdle()
        events.emit(KbotEvent.MessageAppended(SID, ChatMessage(Role.ASSISTANT, listOf(ContentBlock.ToolUse("t", "phone_tap", JsonObject(emptyMap()))))))
        advanceUntilIdle()
        assertEquals(emptyList(), voice.spoken)
    }

    @Test
    fun `操作途中遇到敏感操作，确认请求照念`() = runTest(dispatcher) {
        val vm = started()
        voice.scripted.send("给张三发消息")
        advanceUntilIdle()
        events.emit(narration("我先打开微信", "t1"))
        events.emit(KbotEvent.ConfirmationRequested(request))
        sessions.setState(SID, SessionState.AWAITING_CONFIRMATION)
        advanceUntilIdle()
        assertEquals(listOf("确认：给张三发消息"), voice.spoken)
        assertNotNull(vm.state.value.confirmation)
    }

    @Test
    fun `需要确认时念出说明，说同意就放行`() = runTest(dispatcher) {
        val vm = started()
        voice.scripted.send("给张三发消息")
        advanceUntilIdle()
        sessions.setState(SID, SessionState.AWAITING_CONFIRMATION)
        events.emit(KbotEvent.ConfirmationRequested(request))
        advanceUntilIdle()
        assertEquals("确认：给张三发消息", voice.spoken.last())
        assertEquals(VoicePhase.CONFIRMING, vm.state.value.phase)
        assertEquals(2, voice.listenCalls) // 一次听指令，一次听回答

        voice.scripted.send("同意。")
        advanceUntilIdle()
        assertEquals(listOf("r1" to ConfirmationDecision.APPROVED), runtime.resolved)
    }

    @Test
    fun `说拒绝就拒绝，听不清再问一次，两次都不清楚就等按钮`() = runTest(dispatcher) {
        val vm = started()
        voice.scripted.send("给张三发消息")
        advanceUntilIdle()
        sessions.setState(SID, SessionState.AWAITING_CONFIRMATION)
        events.emit(KbotEvent.ConfirmationRequested(request))
        advanceUntilIdle()
        voice.scripted.send("嗯啊哈")
        advanceUntilIdle()
        assertEquals(2, voice.spoken.count { it == "确认：给张三发消息" }) // 问了第二遍
        voice.scripted.send(null)
        advanceUntilIdle()
        assertTrue(runtime.resolved.isEmpty())
        assertNotNull(vm.state.value.confirmation) // 还在等按钮

        vm.resolveConfirmation(true)
        assertEquals(listOf("r1" to ConfirmationDecision.APPROVED), runtime.resolved)
    }

    @Test
    fun `口头拒绝`() = runTest(dispatcher) {
        started()
        voice.scripted.send("删照片")
        advanceUntilIdle()
        sessions.setState(SID, SessionState.AWAITING_CONFIRMATION)
        events.emit(KbotEvent.ConfirmationRequested(request))
        advanceUntilIdle()
        voice.scripted.send("不行")
        advanceUntilIdle()
        assertEquals(listOf("r1" to ConfirmationDecision.DENIED), runtime.resolved)
    }

    @Test
    fun `点按钮回答时中断口头等待`() = runTest(dispatcher) {
        val vm = started()
        voice.scripted.send("发消息")
        advanceUntilIdle()
        sessions.setState(SID, SessionState.AWAITING_CONFIRMATION)
        events.emit(KbotEvent.ConfirmationRequested(request))
        advanceUntilIdle()
        vm.resolveConfirmation(false)
        events.emit(KbotEvent.ConfirmationResolved(SID, "r1", false))
        advanceUntilIdle()
        assertEquals(listOf("r1" to ConfirmationDecision.DENIED), runtime.resolved) // 只回答了一次
        assertEquals(null, vm.state.value.confirmation)
    }

    @Test
    fun `连续三次没听到话就暂停，点一下继续`() = runTest(dispatcher) {
        val vm = started()
        repeat(3) { voice.scripted.send(null); advanceUntilIdle() }
        assertEquals(3, voice.listenCalls)
        assertEquals(VoicePhase.PAUSED, vm.state.value.phase)

        advanceTimeBy(10_000)
        assertEquals(3, voice.listenCalls) // 暂停后不再听

        assertEquals(TapAction.RESUME, vm.onAvatarTap())
        advanceUntilIdle()
        assertEquals(4, voice.listenCalls)
    }

    @Test
    fun `识别器出错时暂停并给出原因`() = runTest(dispatcher) {
        val vm = started()
        voice.errorOnNull = "语音识别需要联网，但网络不通"
        voice.scripted.send(null)
        advanceUntilIdle()
        assertEquals(VoicePhase.PAUSED, vm.state.value.phase)
        assertEquals("语音识别需要联网，但网络不通", vm.state.value.listenError)
    }

    @Test
    fun `听的时候点一下暂停`() = runTest(dispatcher) {
        val vm = started()
        assertEquals(TapAction.PAUSE, vm.onAvatarTap())
        advanceUntilIdle()
        assertEquals(VoicePhase.PAUSED, vm.state.value.phase)
    }

    @Test
    fun `没有识别服务时不听，界面给说明`() = runTest(dispatcher) {
        voice.available = false
        val vm = started()
        assertEquals(VoicePhase.UNAVAILABLE, vm.state.value.phase)
        assertEquals(0, voice.listenCalls)
    }

    @Test
    fun `没有麦克风权限时不听，授权后开始`() = runTest(dispatcher) {
        val vm = started(granted = false)
        assertEquals(VoicePhase.NEED_PERMISSION, vm.state.value.phase)
        assertEquals(0, voice.listenCalls)
        vm.setMicPermission(true)
        advanceUntilIdle()
        assertEquals(1, voice.listenCalls)
    }

    @Test
    fun `页面进后台时取消正在听的识别，回来继续`() = runTest(dispatcher) {
        val vm = started()
        assertEquals(1, voice.listenCalls)
        vm.setForeground(false)
        advanceUntilIdle()
        assertEquals(VoicePhase.PAUSED, vm.state.value.phase)
        vm.setForeground(true)
        advanceUntilIdle()
        assertEquals(2, voice.listenCalls)
    }

    @Test
    fun `bot 正在忙时说话被拒绝，给出提示`() = runTest(dispatcher) {
        val vm = started()
        runtime.accept = false
        voice.scripted.send("在吗")
        advanceUntilIdle()
        assertEquals(com.konglong.kbot.ui.voice.VoiceNotice.BUSY, vm.state.value.notice)
        assertTrue(vm.state.value.phase != VoicePhase.THINKING)
    }

    @Test
    fun `运行失败时念出原因`() = runTest(dispatcher) {
        started()
        voice.scripted.send("干活")
        advanceUntilIdle()
        sessions.setState(SID, SessionState.FAILED, "步数用完了")
        advanceUntilIdle()
        assertEquals("失败：步数用完了", voice.spoken.last())
    }

    @Test
    fun `离开页面时停止朗读并释放引擎，不再听`() = runTest(dispatcher) {
        val vm = started()
        val calls = voice.listenCalls
        vm.detach()
        advanceUntilIdle()
        assertTrue(voice.released > 0)
        assertTrue(voice.stopCalls > 0)
        voice.scripted.send("还在吗")
        advanceUntilIdle()
        assertEquals(calls, voice.listenCalls)
    }

    @Test fun `快答首句先播且落库不重播并补全尾句`() = runTest(dispatcher) {
        started().toggleQuick()
        voice.scripted.send("嗨")
        advanceUntilIdle()
        events.emit(KbotEvent.TextDelta(SID, "第一句。第", speechSafe = true))
        advanceUntilIdle()
        assertEquals(listOf("第一句。"), voice.spoken)
        repeat(2) { events.emit(assistant("第一句。第二句")) }
        advanceUntilIdle()
        assertEquals(listOf("第一句。", "第二句。"), voice.spoken)
    }

    @Test fun `打断后不恢复旧流且工具旁白静音`() = runTest(dispatcher) {
        val vm = started()
        voice.scripted.send("嗨")
        advanceUntilIdle()
        events.emit(KbotEvent.TextDelta(SID, "打开设置。"))
        events.emit(narration("打开设置。", "t"))
        advanceUntilIdle()
        assertTrue(voice.spoken.isEmpty())
        voice.speakGate = CompletableDeferred()
        events.emit(KbotEvent.TextDelta(SID, "一。二。", true))
        advanceUntilIdle()
        vm.interruptSpeech()
        events.emit(KbotEvent.TextDelta(SID, "三。", true))
        events.emit(assistant("一。二。三。"))
        advanceUntilIdle()
        assertEquals(listOf("一。"), voice.spoken)
    }
}
