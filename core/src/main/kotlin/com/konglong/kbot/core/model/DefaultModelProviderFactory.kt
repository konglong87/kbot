package com.konglong.kbot.core.model

import com.konglong.kbot.core.model.anthropic.AnthropicModelProvider
import com.konglong.kbot.core.model.openai.OpenAiCompatibleProvider
import com.konglong.kbot.core.model.openai.OpenAiResponsesProvider

/**
 * 按 [ProviderConfig.kind] 造 Claude（官方 Java SDK）、OpenAI（Responses 接口）或 OpenAI 兼容（Chat Completions）提供方。
 * [fake] 是 FAKE 种类用的提供方（端到端演示），由 :app 传入。
 */
class DefaultModelProviderFactory(private val fake: ModelProvider? = null) : ModelProviderFactory {
    override fun create(config: ProviderConfig): ModelProvider = when (config.kind) {
        ProviderKind.FAKE -> fake ?: error("没有配置假模型")
        ProviderKind.ANTHROPIC -> AnthropicModelProvider(config)
        ProviderKind.OPENAI -> OpenAiResponsesProvider(config)
        ProviderKind.OPENAI_COMPATIBLE -> OpenAiCompatibleProvider(config)
    }
}
