package com.konglong.kbot.core.model

import com.konglong.kbot.core.tool.ToolSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

/** 模型提供方种类。FAKE 只用于测试和没有密钥时的端到端演示。 */
@Serializable
enum class ProviderKind { ANTHROPIC, OPENAI_COMPATIBLE, FAKE }

/** 调用一家模型所需的全部配置。apiKey 只在内存里流转，绝不落库、不打日志。 */
data class ProviderConfig(
    val kind: ProviderKind,
    val apiKey: String,
    /** 为空时用该家默认地址。OpenAI 兼容接口填到 `/v1` 为止，例如 `https://api.example.com/v1`。 */
    val baseUrl: String? = null,
    val defaultModel: String,
) {
    override fun toString() = "ProviderConfig(kind=$kind, baseUrl=$baseUrl, defaultModel=$defaultModel)"
}

data class ModelRequest(
    val model: String,
    val system: String,
    val messages: List<ChatMessage>,
    val tools: List<ToolSpec> = emptyList(),
    val maxTokens: Int = 4096,
    val temperature: Double? = null,
)

enum class StopReason { END_TURN, TOOL_USE, MAX_TOKENS, STOP_SEQUENCE, REFUSAL, OTHER }

data class Usage(val inputTokens: Long = 0, val outputTokens: Long = 0)

/** 一次模型调用的完整结果，content 里可能同时有文字和多个工具调用。 */
data class ModelResponse(
    val message: ChatMessage,
    val stopReason: StopReason,
    val usage: Usage = Usage(),
)

/** 流式事件。一次调用以且仅以一个 [Completed] 结束；出错时 Flow 抛 [ModelException]。 */
sealed interface ModelStreamEvent {
    data class TextDelta(val text: String) : ModelStreamEvent
    data class ToolUseStarted(val id: String, val name: String) : ModelStreamEvent
    data class Completed(val response: ModelResponse) : ModelStreamEvent
}

/**
 * 模型提供方。Claude 和 OpenAI 兼容两家都实现它，共用 [ToolSpec] 工具协议。
 * 实现负责把 kbot 的消息格式翻译成各家格式，但**不做重试**，重试由智能体循环统一处理。
 */
interface ModelProvider {
    val kind: ProviderKind
    fun stream(request: ModelRequest): Flow<ModelStreamEvent>
}

fun interface ModelProviderFactory {
    fun create(config: ProviderConfig): ModelProvider
}

/** 模型调用出错。[retryable] 决定智能体循环要不要退避重试。 */
class ModelException(
    val kind: Kind,
    message: String,
    val retryAfterMillis: Long? = null,
    cause: Throwable? = null,
) : Exception(message, cause) {
    enum class Kind { AUTH, RATE_LIMIT, OVERLOADED, NETWORK, BAD_REQUEST, SERVER, CONTEXT_TOO_LONG, UNKNOWN }

    val retryable: Boolean
        get() = kind == Kind.RATE_LIMIT || kind == Kind.OVERLOADED || kind == Kind.NETWORK || kind == Kind.SERVER
}
