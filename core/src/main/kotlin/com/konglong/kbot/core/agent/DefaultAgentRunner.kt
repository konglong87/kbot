package com.konglong.kbot.core.agent

import com.konglong.kbot.core.metrics.ActionProbe
import com.konglong.kbot.core.metrics.StepTiming
import com.konglong.kbot.core.metrics.ToolTiming
import com.konglong.kbot.core.metrics.steadyMillis
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.model.ModelException
import com.konglong.kbot.core.model.ModelProvider
import com.konglong.kbot.core.model.ModelRequest
import com.konglong.kbot.core.model.ModelResponse
import com.konglong.kbot.core.model.ModelStreamEvent
import com.konglong.kbot.core.model.Role
import com.konglong.kbot.core.model.StopReason
import com.konglong.kbot.core.tool.ToolCall
import com.konglong.kbot.core.tool.ToolRegistry
import com.konglong.kbot.core.tool.ToolLabels
import com.konglong.kbot.core.tool.ToolResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.security.MessageDigest

/**
 * 智能体循环：流式调模型 → 顺序执行工具 → 把结果合成一条 USER 消息喂回去。
 *
 * - 可重试的模型错误按指数退避重试（尊重服务端给的等待时间），超过上限或不可重试就返回 [AgentOutcome.Failed]。
 * - 步数用完、连续多步毫无变化、回复被截断、模型拒绝，都以 [AgentOutcome.Stopped] 收尾。
 * - 发给模型的历史会先过 [ContextTrimmer]：只留最近几张截图和几份整屏读屏文字，落库的消息不变。
 * - 协程取消照常向上抛；如果取消发生在工具执行途中，会先给没做完的调用补上「已中断」的结果，
 *   保证落库的对话里每个工具调用都有对应结果，下一轮还能继续用。
 */
class DefaultAgentRunner(
    private val baseBackoffMillis: Long = 1_000,
    private val maxBackoffMillis: Long = 30_000,
    /** 限流、过载且服务端没说要等多久时的起步退避：这类错误一般要几十秒才恢复，1 秒起步太急。 */
    private val busyBackoffMillis: Long = 5_000,
    /** 测试里换成立刻返回的实现。 */
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    /** 发给模型的历史怎么瘦身；落库的消息不受影响。 */
    private val trimPolicy: ContextTrimPolicy = ContextTrimPolicy(),
    /** 只用来算各段用时，要单调递增。 */
    private val clock: () -> Long = ::steadyMillis,
) : AgentRunner {

    override suspend fun run(provider: ModelProvider, input: AgentRunInput, listener: AgentListener): AgentOutcome {
        return try {
            loop(provider, input, listener)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AgentOutcome.Failed(e)
        }
    }

    private suspend fun loop(provider: ModelProvider, input: AgentRunInput, listener: AgentListener): AgentOutcome {
        val limits = input.limits
        val history = input.history.toMutableList()
        val specs = input.tools.specs()
        var step = 0
        var lastFingerprint: String? = null
        var repeats = 0
        var policy = trimPolicy
        val cacheKey = anonymous(input.sessionId)

        while (true) {
            if (step >= limits.maxSteps) {
                return AgentOutcome.Stopped(StopCause.STEP_LIMIT, "已经执行了 ${limits.maxSteps} 步还没完成，先停下了。可以让我接着做。")
            }
            step++
            listener.onStep(step, limits.maxSteps)

            val sentAt = clock()
            var firstOutputAt: Long? = null
            suspend fun ask(messages: List<ChatMessage>) = callWithRetry(
                provider,
                ModelRequest(
                    model = input.model,
                    system = input.systemPrompt,
                    messages = messages,
                    tools = specs,
                    maxTokens = limits.maxTokens,
                    stableSystemLength = input.stablePromptLength,
                    cacheKey = cacheKey,
                ),
                limits.maxRetries,
                listener,
            ) { if (firstOutputAt == null) firstOutputAt = clock() }

            val response = try {
                val messages = ContextTrimmer.trim(history.toList(), policy)
                try {
                    ask(messages)
                } catch (e: ModelException) {
                    // 为了让缓存能复用，平时会多留几屏；这个模型放不下，就改成一超过立刻压，再试一次
                    val shorter = ContextTrimmer.trim(history.toList(), policy.tight())
                    if (e.kind != ModelException.Kind.CONTEXT_TOO_LONG || shorter == messages) throw e
                    policy = policy.tight()
                    ask(shorter)
                }
            } catch (e: ModelException) {
                return AgentOutcome.Failed(e)
            }
            val asked = StepTiming(step, firstOutputAt?.let { it - sentAt }, clock() - sentAt, usage = response.usage)

            val truncated = response.stopReason == StopReason.MAX_TOKENS || response.stopReason == StopReason.REFUSAL
            // 回复被截断或被拒绝时，里面的工具调用可能不完整，不能留在对话里（没人给它回结果）。
            val assistant = if (truncated) {
                response.message.copy(content = response.message.content.filterNot { it is ContentBlock.ToolUse || it is ContentBlock.Reasoning })
            } else {
                response.message
            }
            if (assistant.content.isNotEmpty()) {
                history += assistant
                listener.onMessage(assistant)
            }

            if (truncated) listener.onStepTimed(asked)
            when (response.stopReason) {
                StopReason.MAX_TOKENS ->
                    return AgentOutcome.Stopped(StopCause.MAX_TOKENS, "模型的回复太长被截断了。可以让它分几步来，或者换个说法再试。")
                StopReason.REFUSAL ->
                    return AgentOutcome.Stopped(StopCause.REFUSAL, "模型拒绝处理这个请求。")
                else -> Unit
            }

            val calls = assistant.toolUses
            if (calls.isEmpty()) {
                listener.onStepTimed(asked)
                return AgentOutcome.Finished
            }

            val timings = ArrayList<ToolTiming>(calls.size)
            val results = executeTools(calls, input.tools, input, listener, timings)
            listener.onStepTimed(asked.copy(tools = timings))
            val resultMessage = ChatMessage(Role.USER, calls.zip(results) { call, result -> result.toBlock(call.id) })
            history += resultMessage
            listener.onMessage(resultMessage)

            val fingerprint = fingerprint(calls, results)
            if (fingerprint == lastFingerprint) repeats++ else repeats = 1
            lastFingerprint = fingerprint
            if (limits.maxStepsWithoutProgress > 0 && repeats >= limits.maxStepsWithoutProgress) {
                return AgentOutcome.Stopped(
                    StopCause.NO_PROGRESS,
                    "连续 $repeats 步做了同样的事、屏幕也没有变化，看起来卡住了，先停下了。",
                )
            }
        }
    }

    /** 会话编号只在本机有意义，发出去的是它的摘要。 */
    private fun anonymous(sessionId: String) = MessageDigest.getInstance("SHA-256").digest("kbot:$sessionId".toByteArray())
        .take(16).joinToString("") { "%02x".format(it) }

    // ---- 模型调用与重试 ----

    private suspend fun callWithRetry(
        provider: ModelProvider,
        request: ModelRequest,
        maxRetries: Int,
        listener: AgentListener,
        onOutput: () -> Unit,
    ): ModelResponse {
        var attempt = 0
        while (true) {
            try {
                return callOnce(provider, request, listener, onOutput)
            } catch (e: ModelException) {
                if (!e.retryable || attempt >= maxRetries) throw e
                val busy = e.kind == ModelException.Kind.RATE_LIMIT || e.kind == ModelException.Kind.OVERLOADED
                val base = if (busy) maxOf(baseBackoffMillis, busyBackoffMillis) else baseBackoffMillis
                val backoff = minOf(base shl minOf(attempt, 20), maxBackoffMillis)
                sleep(maxOf(backoff, e.retryAfterMillis ?: 0L))
                attempt++
            }
        }
    }

    private suspend fun callOnce(
        provider: ModelProvider,
        request: ModelRequest,
        listener: AgentListener,
        onOutput: () -> Unit,
    ): ModelResponse {
        var completed: ModelResponse? = null
        provider.stream(request).collect { event ->
            onOutput()
            when (event) {
                is ModelStreamEvent.TextDelta -> listener.onTextDelta(event.text)
                is ModelStreamEvent.ToolUseStarted -> Unit
                is ModelStreamEvent.Completed -> completed = event.response
            }
        }
        // 流没有正常收尾，多半是连接中途断了。
        return completed ?: throw ModelException(ModelException.Kind.NETWORK, "模型的响应没有正常结束")
    }

    // ---- 工具执行 ----

    private suspend fun executeTools(
        calls: List<ContentBlock.ToolUse>,
        tools: ToolRegistry,
        input: AgentRunInput,
        listener: AgentListener,
        timings: MutableList<ToolTiming>,
    ): List<ToolResult> {
        val results = ArrayList<ToolResult>(calls.size)
        try {
            for (call in calls) {
                listener.onToolStarted(call.id, call.name, describeCall(call))
                val probe = ActionProbe(clock)
                val result = withContext(probe) { runTool(call, tools, input) }
                // 工具名来自模型，不认识的不原样记下来
                timings += probe.finish(if (tools[call.name] != null) call.name else "unknown")
                results += result
                listener.onToolFinished(call.id, call.name, !result.isError, describeResult(result))
            }
        } catch (e: CancellationException) {
            // 没执行完的调用补上结果，保持对话可继续。
            withContext(NonCancellable) {
                val pending = calls.drop(results.size)
                val all = results + pending.map { ToolResult.error("用户中断了操作，这一步没有执行。") }
                runCatching {
                    listener.onMessage(ChatMessage(Role.USER, calls.zip(all) { c, r -> r.toBlock(c.id) }))
                }
            }
            throw e
        }
        return results
    }

    private suspend fun runTool(call: ContentBlock.ToolUse, tools: ToolRegistry, input: AgentRunInput): ToolResult {
        val tool = tools[call.name] ?: return ToolResult.error("没有这个工具：${call.name}")
        return try {
            tool.execute(ToolCall(call.id, call.name, call.input), input.toolContext)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            ToolResult.error("工具执行出错：${e.message ?: e.javaClass.simpleName}")
        }
    }

    // ---- 没进展检测与摘要 ----

    /** 同一组调用 + 同样的结果，指纹就一样。图片只比对哈希，免得拼出超大字符串。 */
    private fun fingerprint(calls: List<ContentBlock.ToolUse>, results: List<ToolResult>): String =
        calls.zip(results).joinToString("\u0001") { (call, result) ->
            val body = result.content.joinToString("\u0002") {
                when (it) {
                    is ContentBlock.Text -> it.text
                    is ContentBlock.Image -> "img:${it.base64.length}:${it.base64.hashCode()}"
                    else -> it.toString()
                }
            }
            "${call.name}\u0003${call.input}\u0003${result.isError}\u0003$body"
        }

    private fun describeCall(call: ContentBlock.ToolUse): String = shorten(ToolLabels.describeCall(call.name, call.input))

    private fun describeResult(result: ToolResult): String {
        val text = result.content.filterIsInstance<ContentBlock.Text>().joinToString(" ") { it.text }.trim()
        val hasImage = result.content.any { it is ContentBlock.Image }
        return shorten(
            when {
                text.isNotEmpty() -> ToolLabels.briefResult(text)
                hasImage -> "（返回了截图）"
                else -> "（没有输出）"
            },
        )
    }

    private fun shorten(s: String, max: Int = 120): String {
        val oneLine = s.replace('\n', ' ')
        return if (oneLine.length <= max) oneLine else oneLine.take(max) + "…"
    }
}
