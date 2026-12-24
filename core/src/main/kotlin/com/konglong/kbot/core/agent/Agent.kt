package com.konglong.kbot.core.agent

import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.metrics.StepTiming
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.ModelProvider
import com.konglong.kbot.core.tool.ToolContext
import com.konglong.kbot.core.tool.ToolRegistry

data class AgentLimits(
    /** 一轮最多调用模型几次。 */
    val maxSteps: Int = 40,
    /** 连续多少步屏幕和工具结果都没变化就判定没进展、停下。 */
    val maxStepsWithoutProgress: Int = 4,
    /** 单次模型调用遇到可重试错误时最多重试几次。 */
    val maxRetries: Int = 3,
    val maxTokens: Int = 4096,
)

/** 智能体循环的一轮输入。[history] 已经包含本轮的用户消息。 */
data class AgentRunInput(
    val sessionId: String,
    val bot: BotConfig,
    val model: String,
    val systemPrompt: String,
    val history: List<ChatMessage>,
    val tools: ToolRegistry,
    val toolContext: ToolContext,
    val limits: AgentLimits = AgentLimits(),
    /** [systemPrompt] 开头多少个字符是每轮都不变的。 */
    val stablePromptLength: Int = 0,
)

/** 循环在运行中产出的东西。新消息必须按顺序回调，调用方负责落库和发事件。 */
interface AgentListener {
    fun onTextDelta(text: String) {}
    /** 一条完整的新消息（助手回复或工具结果），按对话顺序。 */
    suspend fun onMessage(message: ChatMessage)
    fun onToolStarted(toolUseId: String, name: String, summary: String) {}
    fun onToolFinished(toolUseId: String, name: String, ok: Boolean, summary: String) {}
    fun onStep(step: Int, maxSteps: Int) {}
    /** 一步做完（模型回复收完、工具都执行完）时的分段用时。中途取消或模型调用失败的那一步没有。 */
    fun onStepTimed(timing: StepTiming) {}
}

sealed interface AgentOutcome {
    /** 模型不再调工具，自然结束。 */
    data object Finished : AgentOutcome
    data class Stopped(val reason: StopCause, val detail: String) : AgentOutcome
    data class Failed(val error: Throwable) : AgentOutcome
}

enum class StopCause { STEP_LIMIT, NO_PROGRESS, MAX_TOKENS, REFUSAL }

/**
 * 智能体循环：调模型 → 执行工具 → 把结果喂回去，直到模型不再调工具或触发停止条件。
 * 协程取消（用户点停止）直接向上抛 CancellationException。
 */
interface AgentRunner {
    suspend fun run(provider: ModelProvider, input: AgentRunInput, listener: AgentListener): AgentOutcome
}
