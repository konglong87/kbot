package com.konglong.kbot.core.model

import com.konglong.kbot.core.tool.ToolSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

/**
 * 模型提供方种类。名字会存进数据库和设置，不要改名。
 * OPENAI 走 OpenAI 自家的 Responses 接口（GPT、Codex 系列），OPENAI_COMPATIBLE 走各家通用的 Chat Completions。
 * FAKE 只用于测试和没有密钥时的端到端演示。
 */
@Serializable
enum class ProviderKind { ANTHROPIC, OPENAI, OPENAI_COMPATIBLE, FAKE }

/** 调用一家模型所需的全部配置。apiKey 只在内存里流转，绝不落库、不打日志。 */
data class ProviderConfig(
    val kind: ProviderKind,
    val apiKey: String,
    /** 为空时用该家默认地址。OpenAI 和兼容接口填到 `/v1` 为止，例如 `https://api.example.com/v1`。 */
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
    /** [system] 开头多少个字符是每轮都不变的，提供方据此决定缓存到哪里。0 表示不区分。 */
    val stableSystemLength: Int = 0,
    /** 同一个会话的请求用同一个匿名标识，帮服务端把它们送到存着缓存的机器上。不含任何用户信息。 */
    val cacheKey: String? = null,
) {
    /** 后面还会带着同样的开头再来问：有工具（会走很多步），或者对话已经有来有回。单问一句的不值得花钱写缓存。 */
    val worthCaching: Boolean get() = tools.isNotEmpty() || messages.size > 1
}

enum class StopReason { END_TURN, TOOL_USE, MAX_TOKENS, STOP_SEQUENCE, REFUSAL, OTHER }

/**
 * [inputTokens] 是整个提示词的长度，已经包含缓存部分。
 * [cacheReadTokens] 从缓存里读的，[cacheWriteTokens] 这次写进缓存的；服务没说时为 null，和 0 不是一回事。
 */
data class Usage(
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val cacheReadTokens: Long? = null,
    val cacheWriteTokens: Long? = null,
)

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
