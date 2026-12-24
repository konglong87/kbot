package com.konglong.kbot.core.agent

import com.konglong.kbot.core.confirm.ConfirmationGate
import com.konglong.kbot.core.metrics.StepTiming
import com.konglong.kbot.core.metrics.StepTimings
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.model.ModelException
import com.konglong.kbot.core.model.Role
import com.konglong.kbot.core.model.StopReason
import com.konglong.kbot.core.screen.ScreenController
import com.konglong.kbot.core.testsupport.FakeTool
import com.konglong.kbot.core.testsupport.FunctionProvider
import com.konglong.kbot.core.testsupport.failWith
import com.konglong.kbot.core.testsupport.reply
import com.konglong.kbot.core.testsupport.scriptedProvider
import com.konglong.kbot.core.testsupport.testBot
import com.konglong.kbot.core.testsupport.toolUse
import com.konglong.kbot.core.tool.ToolContext
import com.konglong.kbot.core.tool.ToolRegistry
import com.konglong.kbot.core.tool.ToolResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import com.konglong.kbot.core.model.ModelProvider
import com.konglong.kbot.core.model.ModelRequest
import com.konglong.kbot.core.model.Usage
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultAgentRunnerTest {
    private class Recorder : AgentListener {
        val messages = mutableListOf<ChatMessage>()
        val deltas = mutableListOf<String>()
        val started = mutableListOf<String>()
        val finished = mutableListOf<Pair<String, Boolean>>()
        val steps = mutableListOf<Int>()
        override fun onTextDelta(text: String) { deltas += text }
        override suspend fun onMessage(message: ChatMessage) { messages += message }
        override fun onToolStarted(toolUseId: String, name: String, summary: String) { started += toolUseId }
        override fun onToolFinished(toolUseId: String, name: String, ok: Boolean, summary: String) { finished += toolUseId to ok }
        override fun onStep(step: Int, maxSteps: Int) { steps += step }
    }

    private val ctx = object : ToolContext {
        override val sessionId = "s1"
        override val botId = "b1"
        override val confirmations = ConfirmationGate { error("不该问确认") }
        override suspend fun screen(): ScreenController = error("不该读屏")
    }

    private val sleeps = mutableListOf<Long>()
    private fun runner() = DefaultAgentRunner(baseBackoffMillis = 1000, maxBackoffMillis = 8000, sleep = { sleeps += it })

    private fun input(vararg tools: FakeTool, limits: AgentLimits = AgentLimits()) = AgentRunInput(
        sessionId = "s1",
        bot = testBot(),
        model = "m",
        systemPrompt = "系统",
        history = listOf(ChatMessage.user("你好")),
        tools = ToolRegistry(tools.toList()),
        toolContext = ctx,
        limits = limits,
    )

    @Test
    fun `每一步分别记下模型和工具的用时，不认识的工具名不原样记`() = runTest {
        var now = 0L
        val tool = FakeTool("tap") { _, _ -> now += 300; ToolResult.text("点好了") }
        val scripted = scriptedProvider(reply("我来点", listOf(toolUse("t1", "tap"), toolUse("t2", "用户的秘密"))), reply("好了"))
        val slow = object : ModelProvider by scripted {
            override fun stream(request: ModelRequest) = flow { now += 900; scripted.stream(request).collect { emit(it); now += 50 } }
        }
        val steps = mutableListOf<StepTiming>()
        val listener = object : AgentListener {
            override suspend fun onMessage(message: ChatMessage) = Unit
            override fun onStepTimed(timing: StepTiming) { steps += timing }
        }
        DefaultAgentRunner(sleep = {}, clock = { now }).run(slow, input(tool), listener)
        assertEquals(listOf(1, 2), steps.map { it.step })
        assertEquals(900, steps[0].firstOutputMs)
        assertTrue(steps[0].modelMs > 900)
        assertEquals(listOf("tap" to 300L, "unknown" to 0L), steps[0].tools.map { it.name to it.totalMs })
        assertTrue(steps[1].tools.isEmpty())
        val cached = steps[0].copy(usage = Usage(1000, 5, 900, 50))
        assertTrue("inputTokens=1000 cacheRead=900 cacheWrite=50" in cached.line(), cached.line())
        assertTrue("cache[n=1 read=900 of=1000 hit=90%]" in StepTimings.summary(listOf(cached, steps[1])))
        assertTrue("cache[" !in StepTimings.summary(steps))
        assertTrue("steps=2 firstOutputMs[n=2 p50=900 p95=900]" in StepTimings.summary(steps), StepTimings.summary(steps))
    }

    @Test
    fun `没有工具调用就直接结束`() = runTest {
        val rec = Recorder()
        val provider = scriptedProvider(reply("你好呀"))
        val outcome = runner().run(provider, input(), rec)
        assertEquals(AgentOutcome.Finished, outcome)
        assertEquals(listOf("你好呀"), rec.deltas)
        assertEquals(listOf("你好呀"), rec.messages.map { it.text })
        assertEquals(listOf(1), rec.steps)
    }

    @Test
    fun `工具调用后把结果喂回去再继续`() = runTest {
        val tool = FakeTool("tap") { _, _ -> ToolResult.text("点好了") }
        val provider = scriptedProvider(
            reply("我来点一下", listOf(toolUse("t1", "tap", "x" to "1"), toolUse("t2", "tap", "x" to "2"))),
            reply("搞定"),
        )
        val rec = Recorder()
        val outcome = runner().run(provider, input(tool), rec)
        assertEquals(AgentOutcome.Finished, outcome)
        assertEquals(listOf("t1", "t2"), tool.calls.map { it.id })
        assertEquals(listOf("t1", "t2"), rec.started)
        assertEquals(listOf("t1" to true, "t2" to true), rec.finished)
        // 助手消息、一条合并的工具结果、最后的助手消息
        assertEquals(listOf(Role.ASSISTANT, Role.USER, Role.ASSISTANT), rec.messages.map { it.role })
        val results = rec.messages[1].content.filterIsInstance<ContentBlock.ToolResult>()
        assertEquals(listOf("t1", "t2"), results.map { it.toolUseId })
        // 第二次请求带着完整历史
        assertEquals(3, provider.requests[1].messages.size)
        assertEquals(listOf(1, 2), rec.steps)
    }

    @Test
    fun `找不到的工具和工具抛异常都变成错误结果`() = runTest {
        val boom = FakeTool("boom") { _, _ -> throw IllegalStateException("炸了") }
        val provider = scriptedProvider(
            reply(calls = listOf(toolUse("a", "nope"), toolUse("b", "boom"))),
            reply("好吧"),
        )
        val rec = Recorder()
        val outcome = runner().run(provider, input(boom), rec)
        assertEquals(AgentOutcome.Finished, outcome)
        val results = rec.messages[1].content.filterIsInstance<ContentBlock.ToolResult>()
        assertTrue(results.all { it.isError })
        assertTrue((results[0].content[0] as ContentBlock.Text).text.contains("没有这个工具"))
        assertTrue((results[1].content[0] as ContentBlock.Text).text.contains("炸了"))
        assertEquals(listOf("a" to false, "b" to false), rec.finished)
    }

    @Test
    fun `取消在工具执行中照常抛出，并给没做完的调用补上结果`() = runTest {
        val started = CompletableDeferred<Unit>()
        val hang = FakeTool("hang") { _, _ -> started.complete(Unit); awaitCancellation() }
        val provider = scriptedProvider(reply(calls = listOf(toolUse("a", "hang"), toolUse("b", "hang"))))
        val rec = Recorder()
        val job = launch { runner().run(provider, input(hang), rec) }
        started.await()
        job.cancel()
        advanceUntilIdle()
        assertTrue(job.isCancelled)
        // 助手消息 + 补的工具结果，两个调用都有结果
        assertEquals(2, rec.messages.size)
        val filler = rec.messages[1].content.filterIsInstance<ContentBlock.ToolResult>()
        assertEquals(listOf("a", "b"), filler.map { it.toolUseId })
        assertTrue(filler.all { it.isError })
    }

    @Test
    fun `模型调用被取消时抛 CancellationException`() = runTest {
        val provider = FunctionProvider { awaitCancellation() }
        val job = launch { runner().run(provider, input(), Recorder()) }
        advanceUntilIdle()
        job.cancel()
        advanceUntilIdle()
        assertTrue(job.isCancelled)
    }

    @Test
    fun `可重试错误指数退避后成功，限流和过载起步更长，并尊重 retryAfter`() = runTest {
        val provider = scriptedProvider(
            failWith(ModelException.Kind.RATE_LIMIT),
            failWith(ModelException.Kind.OVERLOADED, retryAfterMillis = 5000),
            failWith(ModelException.Kind.NETWORK),
            reply("终于好了"),
        )
        val rec = Recorder()
        val outcome = runner().run(provider, input(), rec)
        assertEquals(AgentOutcome.Finished, outcome)
        // 限流起步 5 秒；过载第二次退避 10 秒但被上限 8 秒截住；网络错误按 1 秒起步翻倍到 4 秒
        assertEquals(listOf(5000L, 8000L, 4000L), sleeps)
        assertEquals(listOf("终于好了"), rec.messages.map { it.text })
    }

    @Test
    fun `退避时间不超过上限`() = runTest {
        val provider = scriptedProvider(*Array(6) { failWith(ModelException.Kind.SERVER) }, reply("好"))
        val outcome = runner().run(provider, input(limits = AgentLimits(maxRetries = 6)), Recorder())
        assertEquals(AgentOutcome.Finished, outcome)
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 8000L, 8000L), sleeps)
    }

    @Test
    fun `超过最大重试次数就失败`() = runTest {
        val provider = scriptedProvider(*Array(5) { failWith(ModelException.Kind.RATE_LIMIT) })
        val outcome = runner().run(provider, input(limits = AgentLimits(maxRetries = 2)), Recorder())
        val failed = assertIs<AgentOutcome.Failed>(outcome)
        assertEquals(ModelException.Kind.RATE_LIMIT, (failed.error as ModelException).kind)
        assertEquals(2, sleeps.size)
        assertEquals(3, provider.requests.size)
    }

    @Test
    fun `不可重试的错误立刻失败`() = runTest {
        val provider = scriptedProvider(failWith(ModelException.Kind.AUTH), reply("不该走到"))
        val outcome = runner().run(provider, input(), Recorder())
        val failed = assertIs<AgentOutcome.Failed>(outcome)
        assertEquals(ModelException.Kind.AUTH, (failed.error as ModelException).kind)
        assertTrue(sleeps.isEmpty())
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun `步数用完就停`() = runTest {
        var n = 0
        val tool = FakeTool("tap") { _, _ -> ToolResult.text("屏幕 ${n++}") }
        val provider = FunctionProvider { reply(calls = listOf(toolUse("t$n", "tap", "i" to "$n"))) }
        val outcome = runner().run(provider, input(tool, limits = AgentLimits(maxSteps = 3)), Recorder())
        val stopped = assertIs<AgentOutcome.Stopped>(outcome)
        assertEquals(StopCause.STEP_LIMIT, stopped.reason)
        assertEquals(3, provider.requests.size)
    }

    @Test
    fun `连续几步一模一样就判定没进展`() = runTest {
        val tool = FakeTool("tap") { _, _ -> ToolResult.text("屏幕没变") }
        var n = 0
        // 调用 id 每次不同，但工具名、参数、结果都一样
        val provider = FunctionProvider { reply(calls = listOf(toolUse("t${n++}", "tap", "x" to "1"))) }
        val rec = Recorder()
        val outcome = runner().run(provider, input(tool, limits = AgentLimits(maxSteps = 40, maxStepsWithoutProgress = 3)), rec)
        val stopped = assertIs<AgentOutcome.Stopped>(outcome)
        assertEquals(StopCause.NO_PROGRESS, stopped.reason)
        assertEquals(3, provider.requests.size)
    }

    @Test
    fun `结果有变化就不算没进展`() = runTest {
        var screen = 0
        val tool = FakeTool("tap") { _, _ -> ToolResult.text("屏幕 ${screen++ / 2}") }
        var n = 0
        val provider = FunctionProvider {
            if (n < 6) reply(calls = listOf(toolUse("t${n++}", "tap", "x" to "1"))) else reply("做完了")
        }
        val outcome = runner().run(provider, input(tool, limits = AgentLimits(maxStepsWithoutProgress = 3)), Recorder())
        assertEquals(AgentOutcome.Finished, outcome)
    }

    @Test
    fun `回复被截断时丢掉不完整的工具调用并停下`() = runTest {
        val tool = FakeTool("tap")
        val provider = scriptedProvider(reply("先说一半", listOf(toolUse("t1", "tap")), stop = StopReason.MAX_TOKENS))
        val rec = Recorder()
        val outcome = runner().run(provider, input(tool), rec)
        assertEquals(StopCause.MAX_TOKENS, assertIs<AgentOutcome.Stopped>(outcome).reason)
        assertTrue(tool.calls.isEmpty())
        assertEquals(1, rec.messages.size)
        assertTrue(rec.messages[0].toolUses.isEmpty())
    }

    @Test
    fun `模型拒绝时以 REFUSAL 停下`() = runTest {
        val provider = scriptedProvider(reply("", stop = StopReason.REFUSAL))
        val rec = Recorder()
        val outcome = runner().run(provider, input(), rec)
        assertEquals(StopCause.REFUSAL, assertIs<AgentOutcome.Stopped>(outcome).reason)
        assertTrue(rec.messages.isEmpty())
    }

    @Test
    fun `流没有收尾按网络错误重试`() = runTest {
        var n = 0
        val provider = FunctionProvider {
            if (n++ == 0) com.konglong.kbot.core.testsupport.Step.Reply(emptyList()) else reply("好")
        }
        val outcome = runner().run(provider, input(), Recorder())
        assertEquals(AgentOutcome.Finished, outcome)
        assertEquals(2, provider.requests.size)
    }

    @Test
    fun `非模型异常变成 Failed`() = runTest {
        val provider = scriptedProvider(com.konglong.kbot.core.testsupport.Step.Fail(IllegalStateException("别的错")))
        val outcome = runner().run(provider, input(), Recorder())
        assertIs<IllegalStateException>(assertIs<AgentOutcome.Failed>(outcome).error)
    }

    @Test
    fun `取消异常不会被吞掉`() = runTest {
        val provider = scriptedProvider(com.konglong.kbot.core.testsupport.Step.Fail(CancellationException("取消")))
        assertFailsWith<CancellationException> { runner().run(provider, input(), Recorder()) }
    }
}
