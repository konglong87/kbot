package com.konglong.kbot.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** 对话里的说话方。系统提示词不算消息，单独放在 [ModelRequest.system]。 */
@Serializable
enum class Role { USER, ASSISTANT }

/**
 * 一条对话消息。工具结果按两家接口的共同约定，放在 USER 消息里作为 [ContentBlock.ToolResult]。
 */
@Serializable
data class ChatMessage(
    val role: Role,
    val content: List<ContentBlock>,
) {
    val text: String get() = content.filterIsInstance<ContentBlock.Text>().joinToString("") { it.text }
    val toolUses: List<ContentBlock.ToolUse> get() = content.filterIsInstance<ContentBlock.ToolUse>()

    companion object {
        fun user(text: String) = ChatMessage(Role.USER, listOf(ContentBlock.Text(text)))
        fun assistant(text: String) = ChatMessage(Role.ASSISTANT, listOf(ContentBlock.Text(text)))
    }
}

/** 消息内容块。持久化时整条 content 列表序列化成 JSON 存进数据库。 */
@Serializable
sealed interface ContentBlock {
    @Serializable
    @SerialName("text")
    data class Text(val text: String) : ContentBlock

    /** 图片，[base64] 为不带 data: 前缀的 Base64 数据。 */
    @Serializable
    @SerialName("image")
    data class Image(val mediaType: String, val base64: String) : ContentBlock

    /** 模型发起的工具调用。[id] 由模型提供方给出，回结果时原样带回。 */
    @Serializable
    @SerialName("tool_use")
    data class ToolUse(val id: String, val name: String, val input: JsonObject) : ContentBlock

    /**
     * 模型的推理内容，由服务端加密，kbot 看不懂也不展示，下一步原样带回去，模型才能接着想。
     * 只有 [owner] 那一家认识，发给别家时要去掉。
     */
    @Serializable
    @SerialName("reasoning")
    data class Reasoning(val owner: ProviderKind, val item: JsonObject) : ContentBlock

    /** 工具执行结果，只允许文字和图片。 */
    @Serializable
    @SerialName("tool_result")
    data class ToolResult(
        val toolUseId: String,
        val content: List<ContentBlock>,
        val isError: Boolean = false,
    ) : ContentBlock
}
