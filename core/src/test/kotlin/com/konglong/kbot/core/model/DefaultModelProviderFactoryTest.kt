package com.konglong.kbot.core.model

import com.konglong.kbot.core.model.anthropic.AnthropicModelProvider
import com.konglong.kbot.core.model.openai.OpenAiCompatibleProvider
import kotlinx.coroutines.flow.emptyFlow
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame

class DefaultModelProviderFactoryTest {
    private fun config(kind: ProviderKind) = ProviderConfig(kind, "k", null, "m")

    @Test
    fun `按种类造对应的提供方`() {
        val factory = DefaultModelProviderFactory()
        assertIs<AnthropicModelProvider>(factory.create(config(ProviderKind.ANTHROPIC)))
        assertIs<OpenAiCompatibleProvider>(factory.create(config(ProviderKind.OPENAI_COMPATIBLE)))
    }

    @Test
    fun `FAKE 用构造参数里的假模型`() {
        val fake = object : ModelProvider {
            override val kind = ProviderKind.FAKE
            override fun stream(request: ModelRequest) = emptyFlow<ModelStreamEvent>()
        }
        assertSame(fake, DefaultModelProviderFactory(fake).create(config(ProviderKind.FAKE)))
    }

    @Test
    fun `没有假模型时请求 FAKE 会报错`() {
        assertFailsWith<IllegalStateException> { DefaultModelProviderFactory().create(config(ProviderKind.FAKE)) }
    }
}
