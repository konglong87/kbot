package com.konglong.kbot.core.session

import com.konglong.kbot.core.agent.AgentLimits
import com.konglong.kbot.core.agent.DefaultAgentRunner
import com.konglong.kbot.core.confirm.ConfirmationDecision
import com.konglong.kbot.core.confirm.ConfirmationRequest
import com.konglong.kbot.core.confirm.SensitiveKind
import com.konglong.kbot.core.event.FlowEventBus
import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.model.ModelException
import com.konglong.kbot.core.model.ModelProvider
import com.konglong.kbot.core.model.ModelProviderFactory
import com.konglong.kbot.core.model.ProviderConfig
import com.konglong.kbot.core.model.ProviderKind
import com.konglong.kbot.core.model.Role
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.FifoDisplayArbiter
import com.konglong.kbot.core.testsupport.FakeScreenFactory
import com.konglong.kbot.core.testsupport.FakeSettings
import com.konglong.kbot.core.testsupport.FakeTool
import com.konglong.kbot.core.testsupport.FakeVirtualDisplayHost
import com.konglong.kbot.core.testsupport.FunctionProvider
import com.konglong.kbot.core.testsupport.InMemoryBots
import com.konglong.kbot.core.testsupport.InMemoryMessages
import com.konglong.kbot.core.testsupport.InMemorySessions
import com.konglong.kbot.core.testsupport.Step
import com.konglong.kbot.core.testsupport.failWith
import com.konglong.kbot.core.testsupport.reply
import com.konglong.kbot.core.testsupport.testBot
import com.konglong.kbot.core.testsupport.toolUse
import com.konglong.kbot.core.tool.ToolRegistry
import com.konglong.kbot.core.tool.ToolResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultSessionRuntimeTest {
    private inner class Env(
        scope: TestScope,
        tools: List<FakeTool> = emptyList(),
        limits: AgentLimits = AgentLimits(),
        virtualHost: FakeVirtualDisplayHost? = null,
        bot: com.konglong.kbot.core.bot.BotConfig? = testBot(),
        hasKey: Boolean = true,
        clock: () -> Long = { 1_000L },
        contributors: List<PromptContributor> = emptyList(),
        trace: (String) -> Unit = {},
    ) {
        val bots = InMemoryBots()
        val sessions = InMemorySessions()
        val messages = InMemoryMessages()
        val bus = FlowEventBus(4096)
        val arbiter = FifoDisplayArbiter()
        val screens = FakeScreenFactory()
        val events = mutableListOf<KbotEvent>()
        val settings = FakeSettings(
            if (hasKey) mutableMapOf(ProviderKind.FAKE to ProviderConfig(ProviderKind.FAKE, "", null, "fake-model")) else mutableMapOf(),
        )
        var model: ModelProvider = FunctionProvider { reply("好的") }
        val factory = ModelProviderFactory { model }
        val host = virtualHost
        val runtime: DefaultSessionRuntime
        val toolList = tools

        init {
            scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) { bus.events.collect { events += it } }
            runtime = DefaultSessionRuntime(
                scope = scope.backgroundScope,
                bots = bots, sessions = sessions, messages = messages, settings = settings,
                providers = factory,
                agent = DefaultAgentRunner(sleep = {}),
                tools = ToolRegistry(tools),
                events = bus, arbiter = arbiter, screens = screens,
                virtualDisplays = virtualHost,
                limits = limits,
                clock = clock,
                contributors = contributors,
                trace = trace,
            )
            if (bot != null) kotlinx.coroutines.runBlocking { bots.upsert(bot) }
        }

        suspend fun newSession(mode: DisplayMode = DisplayMode.MAIN, botId: String = "b1") = sessions.create(botId, "任务", mode)
        suspend fun state(id: String) = sessions.get(id)!!.state
        suspend fun awaitState(id: String, state: SessionState) {
            try {
                withTimeout(10_000) { sessions.observe(id).first { it?.state == state } }
            } catch (e: TimeoutCancellationException) {
                throw AssertionError("等不到状态 $state，现在是 ${sessions.get(id)?.state}，lastError=${sessions.get(id)?.lastError}")
            }
        }
        suspend fun awaitEvent(predicate: (KbotEvent) -> Boolean): KbotEvent {
            withTimeout(10_000) {
                while (events.none(predicate)) kotlinx.coroutines.yield()
            }
            return events.first(predicate)
        }
        inline fun <reified E : KbotEvent> eventsOf() = events.filterIsInstance<E>()
    }

    private fun toolCallThenDone(toolName: String = "tap", args: Array<Pair<String, String>> = emptyArray()) = FunctionProvider { req ->
        val last = req.messages.last()
        if (last.content.any { it is ContentBlock.ToolResult }) reply("做完了") else reply("我来操作", listOf(toolUse("t1", toolName, *args)))
    }

    // ---- 正常路径 ----

    @Test fun quickVoiceDisablesToolsForOneTurnOnly() = runTest {
        val env = Env(this, tools = listOf(FakeTool("tap", "phone")))
        val model = FunctionProvider { reply("你好。") }
        env.model = model
        val s = env.newSession()
        for (enabled in listOf(false, true)) {
            assertTrue(env.runtime.send(s.id, UserTurn("hi", allowTools = enabled)))
            env.awaitState(s.id, SessionState.COMPLETED)
            assertEquals(enabled, model.requests.last().tools.isNotEmpty())
            assertEquals(!enabled, env.eventsOf<KbotEvent.TextDelta>().last().speechSafe)
        }
    }

    @Test
    fun `一问一答正常结束`() = runTest {
        val env = Env(this)
        env.model = FunctionProvider { reply("你好，我是小可") }
        val s = env.newSession()
        assertTrue(env.runtime.send(s.id, UserTurn("你好")))
        env.awaitState(s.id, SessionState.COMPLETED)

        val stored = env.messages.list(s.id)
        assertEquals(listOf(Role.USER, Role.ASSISTANT), stored.map { it.role })
        assertEquals("你好，我是小可", stored[1].text)
        val session = env.sessions.get(s.id)!!
        assertEquals("你好，我是小可", session.lastPreview)
        assertEquals(1_000L, session.updatedAtMillis)
        assertNull(session.lastError)

        // 事件：状态 IDLE→RUNNING→COMPLETED，文字片段，两条消息
        val states = env.eventsOf<KbotEvent.StateChanged>().map { it.from to it.to }
        assertEquals(listOf(SessionState.IDLE to SessionState.RUNNING, SessionState.RUNNING to SessionState.COMPLETED), states)
        assertEquals(listOf("你好，我是小可"), env.eventsOf<KbotEvent.TextDelta>().map { it.text })
        assertEquals(2, env.eventsOf<KbotEvent.MessageAppended>().size)
        assertEquals(1, env.eventsOf<KbotEvent.Progress>().first().step)
    }

    @Test
    fun `时间和记忆变了，系统提示词开头那段仍然一个字不差`() = runTest {
        var now = 0L
        val memory = object : PromptContributor {
            override suspend fun contributeStable(bot: com.konglong.kbot.core.bot.BotConfig, session: Session) = "怎么记东西"
            override suspend fun contribute(bot: com.konglong.kbot.core.bot.BotConfig, session: Session, history: List<ChatMessage>) = "记忆 $now"
        }
        val logs = mutableListOf<String>()
        val env = Env(this, tools = listOf(FakeTool("tap", "phone")), clock = { now }, contributors = listOf(memory), trace = logs::add)
        val model = toolCallThenDone()
        env.model = model
        val s = env.newSession()
        for (turn in 1..2) {
            now = turn * 3_600_000L
            env.runtime.send(s.id, UserTurn("第 $turn 句"))
            env.awaitState(s.id, SessionState.COMPLETED)
        }
        // 同一轮的两步：系统提示词完全一样，对话只往后长
        val (first, second) = model.requests
        assertEquals(first.system, second.system)
        assertEquals(first.messages, second.messages.take(first.messages.size))
        // 两轮之间：开头一样，变的都在后面
        val later = model.requests.last()
        assertTrue(first.stableSystemLength > 100)
        assertEquals(first.system.take(first.stableSystemLength), later.system.take(later.stableSystemLength))
        assertTrue(first.system != later.system)
        assertTrue("怎么记东西" in first.system.take(first.stableSystemLength))
        for (changing in listOf("现在是", "记忆 3600000")) assertTrue(changing in first.system.drop(first.stableSystemLength), changing)
        // 同一个会话的标识不变，而且看不出会话编号
        assertEquals(1, model.requests.map { it.cacheKey }.distinct().size)
        assertTrue(s.id !in first.cacheKey!!)
        assertTrue(logs.any { "cacheRead=null" in it })
    }

    @Test
    fun `请求里带系统提示词、bot 人设和过滤后的工具、配置里的默认模型`() = runTest {
        val phone = FakeTool("tap", "phone")
        val web = FakeTool("search", "web")
        val env = Env(this, tools = listOf(phone, web))
        val provider = FunctionProvider { reply("好") }
        env.model = provider
        val s = env.newSession()
        env.runtime.send(s.id, UserTurn("hi"))
        env.awaitState(s.id, SessionState.COMPLETED)
        val request = provider.requests.single()
        assertEquals("fake-model", request.model)
        assertEquals(listOf("tap"), request.tools.map { it.name })
        assertTrue(request.system.contains("小可"))
        assertTrue(request.system.contains("爱帮忙的小助手"))
        assertTrue(request.system.contains("轻松随和"))
        assertTrue(request.system.contains("操作手机"))
    }

    @Test
    fun `没开手机工具组时系统提示词里没有操作手机的说明`() = runTest {
        val env = Env(this, tools = listOf(FakeTool("tap", "phone")), bot = testBot(groups = emptySet()))
        val provider = FunctionProvider { reply("好") }
        env.model = provider
        val s = env.newSession()
        env.runtime.send(s.id, UserTurn("hi"))
        env.awaitState(s.id, SessionState.COMPLETED)
        assertTrue(provider.requests.single().tools.isEmpty())
        assertFalse(provider.requests.single().system.contains("操作手机"))
    }

    @Test
    fun `bot 指定的模型优先于默认模型`() = runTest {
        val env = Env(this, bot = testBot().let { it.copy(model = it.model.copy(model = "my-model")) })
        val provider = FunctionProvider { reply("好") }
        env.model = provider
        val s = env.newSession()
        env.runtime.send(s.id, UserTurn("hi"))
        env.awaitState(s.id, SessionState.COMPLETED)
        assertEquals("my-model", provider.requests.single().model)
    }

    @Test
    fun `工具调用：消息、事件按顺序落库和发出`() = runTest {
        val tap = FakeTool("tap") { _, _ -> ToolResult.text("点好了") }
        val env = Env(this, tools = listOf(tap))
        env.model = toolCallThenDone()
        val s = env.newSession()
        env.runtime.send(s.id, UserTurn("帮我点一下"))
        env.awaitState(s.id, SessionState.COMPLETED)

        val stored = env.messages.list(s.id)
        assertEquals(listOf(Role.USER, Role.ASSISTANT, Role.USER, Role.ASSISTANT), stored.map { it.role })
        assertEquals("t1", stored[2].content.filterIsInstance<ContentBlock.ToolResult>().single().toolUseId)
        assertEquals(1, tap.calls.size)
        assertEquals("t1", env.eventsOf<KbotEvent.ToolStarted>().single().toolUseId)
        val finished = env.eventsOf<KbotEvent.ToolFinished>().single()
        assertTrue(finished.ok)
        assertEquals(listOf(1, 2), env.eventsOf<KbotEvent.Progress>().map { it.step })
        // 摘要取最近一条有文字的消息
        assertEquals("做完了", env.sessions.get(s.id)!!.lastPreview)
    }

    @Test
    fun `用户带图片的消息一起落库`() = runTest {
        val env = Env(this)
        val provider = FunctionProvider { reply("看到了") }
        env.model = provider
        val s = env.newSession()
        env.runtime.send(s.id, UserTurn("看图", listOf(ContentBlock.Image("image/png", "QUJD"))))
        env.awaitState(s.id, SessionState.COMPLETED)
        val first = env.messages.list(s.id).first()
        assertTrue(first.content.any { it is ContentBlock.Image })
        assertEquals("看图", first.text)
    }

    // ---- 不能开始 ----

    @Test
    fun `没配 API Key 就失败，并说明哪家没配`() = runTest {
        val env = Env(this, hasKey = false)
        val s = env.newSession()
        assertTrue(env.runtime.send(s.id, UserTurn("你好")))
        env.awaitState(s.id, SessionState.FAILED)
        assertEquals("还没配置 演示模型 的 API Key", env.sessions.get(s.id)!!.lastError)
    }

    @Test
    fun `Claude 没配密钥时提示里写 Claude`() = runTest {
        val env = Env(this, hasKey = false, bot = testBot(provider = ProviderKind.ANTHROPIC))
        val s = env.newSession()
        env.runtime.send(s.id, UserTurn("你好"))
        env.awaitState(s.id, SessionState.FAILED)
        assertEquals("还没配置 Claude 的 API Key", env.sessions.get(s.id)!!.lastError)
    }

    @Test
    fun `bot 被删了就失败`() = runTest {
        val env = Env(this, bot = null)
        val s = env.newSession(botId = "不存在")
        env.runtime.send(s.id, UserTurn("你好"))
        env.awaitState(s.id, SessionState.FAILED)
        assertTrue(env.sessions.get(s.id)!!.lastError!!.contains("bot"))
    }

    @Test
    fun `正在运行时再发返回 false`() = runTest {
        val release = CompletableDeferred<Unit>()
        val env = Env(this)
        env.model = FunctionProvider { release.await(); reply("好") }
        val s = env.newSession()
        assertTrue(env.runtime.send(s.id, UserTurn("一")))
        env.awaitState(s.id, SessionState.RUNNING)
        assertFalse(env.runtime.send(s.id, UserTurn("二")))
        release.complete(Unit)
        env.awaitState(s.id, SessionState.COMPLETED)
        // 第二句没有被落库
        assertEquals(2, env.messages.list(s.id).size)
        // 结束后又可以发了
        assertTrue(env.runtime.send(s.id, UserTurn("三")))
        env.awaitState(s.id, SessionState.COMPLETED)
    }

    @Test
    fun `不存在的 session 返回 false`() = runTest {
        val env = Env(this)
        assertFalse(env.runtime.send("没有", UserTurn("你好")))
    }

    @Test
    fun `失败后可以重新发`() = runTest {
        val env = Env(this)
        var fail = true
        env.model = FunctionProvider { if (fail) failWith(ModelException.Kind.AUTH) else reply("好了") }
        val s = env.newSession()
        env.runtime.send(s.id, UserTurn("一"))
        env.awaitState(s.id, SessionState.FAILED)
        fail = false
        assertTrue(env.runtime.send(s.id, UserTurn("二")))
        env.awaitState(s.id, SessionState.COMPLETED)
        assertNull(env.sessions.get(s.id)!!.lastError)
    }

    // ---- 模型错误、重试、限制 ----

    @Test
    fun `可重试错误重试后成功`() = runTest {
        val env = Env(this)
        var n = 0
        env.model = FunctionProvider { if (n++ < 2) failWith(ModelException.Kind.OVERLOADED) else reply("终于") }
        val s = env.newSession()
        env.runtime.send(s.id, UserTurn("你好"))
        env.awaitState(s.id, SessionState.COMPLETED)
        assertEquals(3, n)
    }

    @Test
    fun `不可重试的错误变成失败并写中文原因`() = runTest {
        val env = Env(this)
        env.model = FunctionProvider { failWith(ModelException.Kind.AUTH) }
        val s = env.newSession()
        env.runtime.send(s.id, UserTurn("你好"))
        env.awaitState(s.id, SessionState.FAILED)
        assertTrue(env.sessions.get(s.id)!!.lastError!!.contains("API Key"))
        assertEquals(1, env.eventsOf<KbotEvent.StateChanged>().count { it.to == SessionState.FAILED })
    }

    @Test
    fun `重试用尽也是失败`() = runTest {
        val env = Env(this, limits = AgentLimits(maxRetries = 1))
        env.model = FunctionProvider { failWith(ModelException.Kind.RATE_LIMIT) }
        val s = env.newSession()
        env.runtime.send(s.id, UserTurn("你好"))
        env.awaitState(s.id, SessionState.FAILED)
        assertTrue(env.sessions.get(s.id)!!.lastError!!.contains("限流"))
    }

    @Test
    fun `步数上限导致失败，lastError 说明原因`() = runTest {
        var n = 0
        val tap = FakeTool("tap") { _, _ -> ToolResult.text("屏幕 ${n++}") }
        val env = Env(this, tools = listOf(tap), limits = AgentLimits(maxSteps = 3))
        env.model = FunctionProvider { reply(calls = listOf(toolUse("t$n", "tap", "i" to "$n"))) }
        val s = env.newSession()
        env.runtime.send(s.id, UserTurn("一直点"))
        env.awaitState(s.id, SessionState.FAILED)
        assertTrue(env.sessions.get(s.id)!!.lastError!!.contains("3 步"))
        assertEquals(3, tap.calls.size)
    }

    @Test
    fun `连续没进展导致失败`() = runTest {
        val tap = FakeTool("tap") { _, _ -> ToolResult.text("屏幕没变") }
        val env = Env(this, tools = listOf(tap), limits = AgentLimits(maxStepsWithoutProgress = 3))
        env.model = FunctionProvider { reply(calls = listOf(toolUse("t${tap.calls.size}", "tap", "x" to "1"))) }
        val s = env.newSession()
        env.runtime.send(s.id, UserTurn("点"))
        env.awaitState(s.id, SessionState.FAILED)
        assertTrue(env.sessions.get(s.id)!!.lastError!!.contains("卡住"))
        assertEquals(3, tap.calls.size)
    }

    // ---- 停止 ----

    @Test
    fun `停止：取消运行、回到 IDLE、工具调用补上结果`() = runTest {
        val started = CompletableDeferred<Unit>()
        val tap = FakeTool("tap") { _, _ -> started.complete(Unit); awaitCancellation() }
        val env = Env(this, tools = listOf(tap))
        env.model = toolCallThenDone()
        val s = env.newSession()
        env.runtime.send(s.id, UserTurn("点"))
        started.await()
        env.runtime.stop(s.id)
        env.awaitState(s.id, SessionState.IDLE)
        assertNull(env.sessions.get(s.id)!!.lastError)
        val stored = env.messages.list(s.id)
        assertEquals(listOf(Role.USER, Role.ASSISTANT, Role.USER), stored.map { it.role })
        val result = stored[2].content.filterIsInstance<ContentBlock.ToolResult>().single()
        assertTrue(result.isError)
        // 停止后可以再发，历史是合法的（工具调用有结果）
        env.model = FunctionProvider { reply("好") }
        assertTrue(env.runtime.send(s.id, UserTurn("继续")))
        env.awaitState(s.id, SessionState.COMPLETED)
    }

    @Test
    fun `停止在模型调用中也会回到 IDLE`() = runTest {
        val env = Env(this)
        env.model = FunctionProvider { awaitCancellation() }
        val s = env.newSession()
        env.runtime.send(s.id, UserTurn("你好"))
        env.awaitState(s.id, SessionState.RUNNING)
        env.runtime.stop(s.id)
        env.awaitState(s.id, SessionState.IDLE)
    }

    @Test
    fun `停止没在运行的 session 什么都不做`() = runTest {
        val env = Env(this)
        val s = env.newSession()
        env.runtime.stop(s.id)
        assertEquals(SessionState.IDLE, env.state(s.id))
    }

    // ---- 确认 ----

    private fun confirmingTool(onDecision: (ConfirmationDecision) -> Unit = {}) = FakeTool("send") { call, ctx ->
        val decision = ctx.confirmations.ask(ConfirmationRequest("req-1", ctx.sessionId, SensitiveKind.SEND_MESSAGE, "要发送：明天见"))
        onDecision(decision)
        if (decision == ConfirmationDecision.APPROVED) ToolResult.text("已发送") else ToolResult.error("用户拒绝了")
    }

    @Test
    fun `确认：等待期间是 AWAITING_CONFIRMATION，同意后继续`() = runTest {
        var decided: ConfirmationDecision? = null
        val env = Env(this, tools = listOf(confirmingTool { decided = it }))
        env.model = toolCallThenDone("send")
        val s = env.newSession()
        env.runtime.send(s.id, UserTurn("发消息"))
        env.awaitState(s.id, SessionState.AWAITING_CONFIRMATION)
        val requested = env.awaitEvent { it is KbotEvent.ConfirmationRequested } as KbotEvent.ConfirmationRequested
        assertEquals("req-1", requested.request.id)
        assertEquals(s.id, requested.sessionId)

        env.runtime.resolveConfirmation("req-1", ConfirmationDecision.APPROVED)
        env.awaitState(s.id, SessionState.COMPLETED)
        assertEquals(ConfirmationDecision.APPROVED, decided)
        val resolved = env.eventsOf<KbotEvent.ConfirmationResolved>().single()
        assertTrue(resolved.approved)
        val transitions = env.eventsOf<KbotEvent.StateChanged>().map { it.to }
        assertEquals(
            listOf(SessionState.RUNNING, SessionState.AWAITING_CONFIRMATION, SessionState.RUNNING, SessionState.COMPLETED),
            transitions,
        )
    }

    @Test
    fun `确认被拒绝，工具拿到拒绝结果，模型可以接着说`() = runTest {
        val env = Env(this, tools = listOf(confirmingTool()))
        env.model = toolCallThenDone("send")
        val s = env.newSession()
        env.runtime.send(s.id, UserTurn("发消息"))
        env.awaitState(s.id, SessionState.AWAITING_CONFIRMATION)
        env.runtime.resolveConfirmation("req-1", ConfirmationDecision.DENIED)
        env.awaitState(s.id, SessionState.COMPLETED)
        assertFalse(env.eventsOf<KbotEvent.ConfirmationResolved>().single().approved)
        val result = env.messages.list(s.id)[2].content.filterIsInstance<ContentBlock.ToolResult>().single()
        assertTrue(result.isError)
    }

    @Test
    fun `等确认时停止，回到 IDLE 且不再响应这个确认`() = runTest {
        val env = Env(this, tools = listOf(confirmingTool()))
        env.model = toolCallThenDone("send")
        val s = env.newSession()
        env.runtime.send(s.id, UserTurn("发消息"))
        env.awaitState(s.id, SessionState.AWAITING_CONFIRMATION)
        env.runtime.stop(s.id)
        env.awaitState(s.id, SessionState.IDLE)
        env.runtime.resolveConfirmation("req-1", ConfirmationDecision.APPROVED) // 不应出错
        assertTrue(env.eventsOf<KbotEvent.ConfirmationResolved>().isEmpty())
    }

    @Test
    fun `回答一个不存在的确认不会出错`() = runTest {
        val env = Env(this)
        env.runtime.resolveConfirmation("没有这个", ConfirmationDecision.APPROVED)
    }

    // ---- 屏幕：主屏与排队 ----

    @Test
    fun `纯聊天不占屏`() = runTest {
        val env = Env(this, tools = listOf(FakeTool("tap")))
        env.model = FunctionProvider { reply("你好") }
        val s = env.newSession()
        env.runtime.send(s.id, UserTurn("你好"))
        env.awaitState(s.id, SessionState.COMPLETED)
        assertTrue(env.screens.created.isEmpty())
        assertTrue(env.arbiter.occupancy.value.isEmpty())
    }

    @Test
    fun `用了屏的工具会占屏，同一轮只申请一次，结束后释放`() = runTest {
        val holders = mutableListOf<String?>()
        lateinit var env: Env
        val tap = FakeTool("tap") { _, ctx ->
            val first = ctx.screen()
            holders += env.arbiter.occupancy.value[DisplayTarget.Main]?.holder
            assertTrue(first === ctx.screen())
            assertEquals(DisplayTarget.Main, env.runtime.displayOf(ctx.sessionId))
            ToolResult.text("ok")
        }
        env = Env(this, tools = listOf(tap))
        env.model = toolCallThenDone()
        val s = env.newSession()
        env.runtime.send(s.id, UserTurn("点"))
        env.awaitState(s.id, SessionState.COMPLETED)
        assertEquals(listOf<DisplayTarget>(DisplayTarget.Main), env.screens.created)
        assertEquals(listOf<String?>(s.id), holders)
        assertTrue(env.arbiter.occupancy.value.isEmpty())
        assertNull(env.runtime.displayOf(s.id))
    }

    @Test
    fun `两个 session 抢主屏：后来的排队，先来的做完后接着做`() = runTest {
        val gates = mutableMapOf<String, CompletableDeferred<Unit>>()
        val order = mutableListOf<String>()
        val tap = FakeTool("tap") { _, ctx ->
            ctx.screen()
            order += "${ctx.sessionId}-开始"
            gates.getOrPut(ctx.sessionId) { CompletableDeferred() }.await()
            order += "${ctx.sessionId}-结束"
            ToolResult.text("ok")
        }
        val env = Env(this, tools = listOf(tap))
        env.model = toolCallThenDone()
        val a = env.newSession()
        val b = env.newSession()

        env.runtime.send(a.id, UserTurn("A 先来"))
        env.awaitEvent { it is KbotEvent.ToolStarted && it.sessionId == a.id }
        withTimeout(10_000) { while (order.isEmpty()) kotlinx.coroutines.yield() }
        env.runtime.send(b.id, UserTurn("B 后到"))
        // B 在排队，并且说明了
        val queueNote = env.awaitEvent { it is KbotEvent.Progress && it.sessionId == b.id && it.note.contains("排队") } as KbotEvent.Progress
        assertTrue(queueNote.note.contains("1"))
        assertEquals(DisplayTarget.Main, env.arbiter.occupancy.value.keys.single())
        assertEquals(a.id, env.arbiter.occupancy.value.getValue(DisplayTarget.Main).holder)
        assertEquals(listOf(b.id), env.arbiter.occupancy.value.getValue(DisplayTarget.Main).queue)
        assertEquals(SessionState.RUNNING, env.state(b.id))
        assertEquals(listOf("${a.id}-开始"), order)

        gates.getOrPut(a.id) { CompletableDeferred() }.complete(Unit)
        env.awaitState(a.id, SessionState.COMPLETED)
        withTimeout(10_000) { while (order.size < 3) kotlinx.coroutines.yield() }
        assertEquals(listOf("${a.id}-开始", "${a.id}-结束", "${b.id}-开始"), order)
        assertEquals(b.id, env.arbiter.occupancy.value.getValue(DisplayTarget.Main).holder)

        gates.getOrPut(b.id) { CompletableDeferred() }.complete(Unit)
        env.awaitState(b.id, SessionState.COMPLETED)
        assertTrue(env.arbiter.occupancy.value.isEmpty())
    }

    @Test
    fun `排队中的 session 被停止，会从队列里撤掉`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val tap = FakeTool("tap") { _, ctx -> ctx.screen(); gate.await(); ToolResult.text("ok") }
        val env = Env(this, tools = listOf(tap))
        env.model = toolCallThenDone()
        val a = env.newSession()
        val b = env.newSession()
        env.runtime.send(a.id, UserTurn("A"))
        env.awaitEvent { it is KbotEvent.ToolStarted && it.sessionId == a.id }
        env.runtime.send(b.id, UserTurn("B"))
        env.awaitEvent { it is KbotEvent.Progress && it.sessionId == b.id && it.note.contains("排队") }
        env.runtime.stop(b.id)
        env.awaitState(b.id, SessionState.IDLE)
        assertTrue(env.arbiter.occupancy.value.getValue(DisplayTarget.Main).queue.isEmpty())
        gate.complete(Unit)
        env.awaitState(a.id, SessionState.COMPLETED)
    }

    @Test
    fun `失败的一轮也会释放屏幕`() = runTest {
        val tap = FakeTool("tap") { _, ctx -> ctx.screen(); ToolResult.text("ok") }
        val env = Env(this, tools = listOf(tap), limits = AgentLimits(maxSteps = 1))
        env.model = FunctionProvider { reply(calls = listOf(toolUse("t", "tap"))) }
        val s = env.newSession()
        env.runtime.send(s.id, UserTurn("点"))
        env.awaitState(s.id, SessionState.FAILED)
        assertTrue(env.arbiter.occupancy.value.isEmpty())
    }

    // ---- 屏幕：虚拟屏 ----

    @Test
    fun `虚拟屏模式：为 session 建一块专属屏，运行结束后保留，删除 session 后释放`() = runTest {
        val host = FakeVirtualDisplayHost()
        val tap = FakeTool("tap") { _, ctx -> ctx.screen(); ToolResult.text("ok") }
        val env = Env(this, tools = listOf(tap), virtualHost = host)
        env.model = toolCallThenDone()
        val s = env.newSession(DisplayMode.VIRTUAL)
        env.runtime.send(s.id, UserTurn("后台点一下"))
        env.awaitState(s.id, SessionState.COMPLETED)

        assertEquals(1, host.createdSpecs.size)
        assertEquals(DisplayTarget.Virtual(100), env.screens.created.single())
        assertEquals(DisplayTarget.Virtual(100), env.runtime.displayOf(s.id))
        // 占用已释放，但屏还在
        assertTrue(env.arbiter.occupancy.value.isEmpty())
        assertTrue(host.released.isEmpty())

        // 第二轮复用同一块屏
        env.runtime.send(s.id, UserTurn("再点一下"))
        env.awaitState(s.id, SessionState.COMPLETED)
        assertEquals(1, host.createdSpecs.size)
        assertEquals(listOf<DisplayTarget>(DisplayTarget.Virtual(100), DisplayTarget.Virtual(100)), env.screens.created)

        env.sessions.delete(s.id)
        withTimeout(10_000) { while (host.released.isEmpty()) kotlinx.coroutines.yield() }
        assertEquals(listOf(100), host.released)
        assertNull(env.runtime.displayOf(s.id))
    }

    @Test
    fun `两个虚拟屏 session 各用各的屏，互不排队`() = runTest {
        val host = FakeVirtualDisplayHost()
        val gate = CompletableDeferred<Unit>()
        val tap = FakeTool("tap") { _, ctx -> ctx.screen(); gate.await(); ToolResult.text("ok") }
        val env = Env(this, tools = listOf(tap), virtualHost = host)
        env.model = toolCallThenDone()
        val a = env.newSession(DisplayMode.VIRTUAL)
        val b = env.newSession(DisplayMode.VIRTUAL)
        env.runtime.send(a.id, UserTurn("A"))
        env.runtime.send(b.id, UserTurn("B"))
        withTimeout(10_000) { while (env.screens.created.size < 2) kotlinx.coroutines.yield() }
        assertEquals(2, env.arbiter.occupancy.value.size)
        assertTrue(env.eventsOf<KbotEvent.Progress>().none { it.note.contains("排队") })
        gate.complete(Unit)
        env.awaitState(a.id, SessionState.COMPLETED)
        env.awaitState(b.id, SessionState.COMPLETED)
    }

    @Test
    fun `建不了虚拟屏时，把清楚的错误回给模型，session 不会崩`() = runTest {
        val cases = listOf<Pair<FakeVirtualDisplayHost?, String>>(
            null to "没有后台虚拟屏的能力",
            FakeVirtualDisplayHost(available = false) to "无线调试还没有连接",
            FakeVirtualDisplayHost(failCreate = true) to "创建后台虚拟屏失败",
        )
        for ((host, expected) in cases) {
            val tap = FakeTool("tap") { _, ctx -> ctx.screen(); ToolResult.text("ok") }
            val env = Env(this, tools = listOf(tap), virtualHost = host)
            val provider = toolCallThenDone()
            env.model = provider
            val s = env.newSession(DisplayMode.VIRTUAL)
            env.runtime.send(s.id, UserTurn("后台点"))
            env.awaitState(s.id, SessionState.COMPLETED)
            val result = env.messages.list(s.id)[2].content.filterIsInstance<ContentBlock.ToolResult>().single()
            assertTrue(result.isError)
            val text = (result.content.single() as ContentBlock.Text).text
            assertTrue(text.contains(expected), text)
            assertTrue(tap.calls.size == 1)
            assertTrue(env.arbiter.occupancy.value.isEmpty())
            assertNull(env.runtime.displayOf(s.id))
        }
    }

    // ---- 重启恢复 ----

    @Test
    fun `启动时把残留的运行中状态改成失败`() = runTest {
        val env = Env(this)
        val running = env.newSession()
        val waiting = env.newSession()
        val idle = env.newSession()
        val done = env.newSession()
        env.sessions.setState(running.id, SessionState.RUNNING)
        env.sessions.setState(waiting.id, SessionState.AWAITING_CONFIRMATION)
        env.sessions.setState(done.id, SessionState.COMPLETED)
        // 运行时已经在 Env 里建好了，但它只在 send 时才保证恢复完；这里新建一个来模拟重启
        val restarted = DefaultSessionRuntime(
            scope = backgroundScope, bots = env.bots, sessions = env.sessions, messages = env.messages, settings = env.settings,
            providers = env.factory, agent = DefaultAgentRunner(sleep = {}), tools = ToolRegistry(emptyList()),
            events = env.bus, arbiter = env.arbiter, screens = env.screens, virtualDisplays = null,
        )
        env.model = FunctionProvider { reply("好") }
        assertTrue(restarted.send(idle.id, UserTurn("你好")))
        env.awaitState(idle.id, SessionState.COMPLETED)
        for (id in listOf(running.id, waiting.id)) {
            assertEquals(SessionState.FAILED, env.state(id))
            assertEquals("应用重启，上次运行中断", env.sessions.get(id)!!.lastError)
        }
        assertEquals(SessionState.COMPLETED, env.state(done.id))
    }

    @Test
    fun `历史里没有结果的工具调用会在请求里补齐`() = runTest {
        val env = Env(this)
        val provider = FunctionProvider { reply("好") }
        env.model = provider
        val s = env.newSession()
        env.messages.append(s.id, ChatMessage.user("先做点事"))
        env.messages.append(s.id, ChatMessage(Role.ASSISTANT, listOf(ContentBlock.ToolUse("old", "tap", kotlinx.serialization.json.JsonObject(emptyMap())))))
        env.runtime.send(s.id, UserTurn("继续"))
        env.awaitState(s.id, SessionState.COMPLETED)
        val sent = provider.requests.single().messages
        assertEquals(listOf(Role.USER, Role.ASSISTANT, Role.USER), sent.map { it.role })
        val blocks = sent[2].content
        assertIs<ContentBlock.ToolResult>(blocks[0])
        assertEquals("old", (blocks[0] as ContentBlock.ToolResult).toolUseId)
        assertEquals("继续", sent[2].text)
    }
}
