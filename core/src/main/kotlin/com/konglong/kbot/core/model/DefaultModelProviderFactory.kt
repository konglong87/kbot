package com.konglong.kbot.core.model

/**
 * W1 实现：按 [ProviderConfig.kind] 造 Claude（官方 Java SDK）或 OpenAI 兼容（OkHttp + SSE）提供方。
 * [fake] 是 FAKE 种类用的提供方（端到端演示），由 :app 传入。
 */
class DefaultModelProviderFactory(private val fake: ModelProvider? = null) : ModelProviderFactory {
    override fun create(config: ProviderConfig): ModelProvider = when (config.kind) {
        ProviderKind.FAKE -> fake ?: error("没有配置假模型")
        else -> TODO("W1 实现")
    }
}
