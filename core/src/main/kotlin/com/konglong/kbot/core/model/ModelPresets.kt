package com.konglong.kbot.core.model

/**
 * 可选的服务预设。预设只包含公开的地址和模型名，绝不包含 API Key。
 * Provider 仍由 [DefaultModelProviderFactory] 负责创建，预设不改变调用协议。
 */
object ModelPresets {
    data class OpenAiCompatible(
        val baseUrl: String,
        val model: String,
    )

    /** OpenRouter 的动态免费路由；实际模型由服务端选择，可能受共享池限流。 */
    val OPENROUTER_FREE = OpenAiCompatible(
        baseUrl = "https://openrouter.ai/api/v1",
        model = "openrouter/free",
    )

    /** 用户本机 settings.json 中已实测可用的文本/工具模型。密钥仍由用户自己填写。 */
    val GPT_56_SOL = OpenAiCompatible(
        baseUrl = "https://api.example.com/v1",
        model = "gpt-5.6-sol",
    )
}
