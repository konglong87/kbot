package com.konglong.kbot.remote.api

import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.confirm.ConfirmationRequest
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.model.Role
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.session.Session
import com.konglong.kbot.core.tool.ToolLabels
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 协议里用的 JSON 编解码：多余字段忽略，默认值照样输出，方便网页直接读。 */
val ProtocolJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = true
}

@Serializable data class PairRequest(val code: String = "", val name: String = "")
@Serializable data class PairResponse(val clientId: String, val token: String)
@Serializable data class MeResponse(val clientId: String)

@Serializable
data class ErrorBody(val error: String, val message: String, val retryAfterSeconds: Int? = null)

@Serializable
data class BotDto(
    val id: String,
    val name: String,
    /** 头像是 emoji 时有值；图片头像只在手机上，网页用名字首字代替。 */
    val avatarEmoji: String?,
    /** `#RRGGBB`。 */
    val avatarColor: String?,
    val tone: String,
    val greeting: String,
)

@Serializable
data class SessionDto(
    val id: String,
    val botId: String,
    val botName: String?,
    val title: String,
    /** IDLE / RUNNING / AWAITING_CONFIRMATION / COMPLETED / FAILED。 */
    val state: String,
    /** MAIN / VIRTUAL。 */
    val displayMode: String,
    val pinned: Boolean,
    val archived: Boolean,
    val lastPreview: String,
    val lastError: String?,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
)

@Serializable
data class BlockDto(
    /** text / image / tool_use / tool_result。 */
    val type: String,
    val text: String? = null,
    val toolUseId: String? = null,
    val name: String? = null,
    val ok: Boolean? = null,
    val mediaType: String? = null,
)

@Serializable
data class MessageDto(val index: Int, val role: String, val blocks: List<BlockDto>)

@Serializable data class MessagesResponse(val total: Int, val messages: List<MessageDto>)

@Serializable data class SendRequest(val text: String = "")
@Serializable data class NewSessionRequest(val botId: String = "", val title: String? = null, val displayMode: String? = null)
@Serializable data class ConfirmRequest(val approve: Boolean = false)
@Serializable data class OkResponse(val ok: Boolean = true)

@Serializable
data class ConfirmationDto(val requestId: String, val sessionId: String, val kind: String, val summary: String)

@Serializable
data class TaskDto(
    val session: SessionDto,
    val step: Int,
    val maxSteps: Int,
    /** 正在做的事。 */
    val note: String,
    val confirmation: ConfirmationDto?,
    /** `main` 或 `virtual:<id>`；还没拿到屏为 null。 */
    val display: String?,
    /** 在主屏上排第几位（从 1 数）；没在排队为 null。 */
    val queuePosition: Int?,
    /** 有没有虚拟屏画面可以看。 */
    val hasScreen: Boolean,
)

@Serializable
data class DisplayDto(val target: String, val holderSessionId: String?, val holderTitle: String?, val queue: List<QueuedDto>)

@Serializable data class QueuedDto(val sessionId: String, val title: String)

@Serializable
data class DashboardDto(
    val running: List<TaskDto>,
    /** 刚结束的几个，给看板底部用。 */
    val recent: List<SessionDto>,
    val displays: List<DisplayDto>,
    val serverTimeMillis: Long,
)

object Mapping {
    fun targetKey(t: DisplayTarget): String = when (t) {
        DisplayTarget.Main -> "main"
        is DisplayTarget.Virtual -> "virtual:${t.displayId}"
    }

    fun bot(b: BotConfig): BotDto {
        val emoji = b.avatar as? Avatar.Emoji
        return BotDto(
            id = b.id,
            name = b.name,
            avatarEmoji = emoji?.emoji,
            avatarColor = emoji?.let { "#%06X".format(it.backgroundArgb and 0xFFFFFF) },
            tone = b.tone,
            greeting = b.greeting,
        )
    }

    fun session(s: Session, botName: String?) = SessionDto(
        id = s.id,
        botId = s.botId,
        botName = botName,
        title = s.title,
        state = s.state.name,
        displayMode = s.displayMode.name,
        pinned = s.pinned,
        archived = s.archived,
        lastPreview = s.lastPreview,
        lastError = s.lastError,
        createdAtMillis = s.createdAtMillis,
        updatedAtMillis = s.updatedAtMillis,
    )

    fun confirmation(r: ConfirmationRequest) = ConfirmationDto(r.id, r.sessionId, r.kind.name, r.summary)

    private const val RESULT_TEXT_MAX = 2000

    fun message(index: Int, m: ChatMessage) = MessageDto(
        index = index,
        role = if (m.role == Role.USER) "user" else "assistant",
        blocks = m.content.mapNotNull(::block),
    )

    private fun block(b: ContentBlock): BlockDto? = when (b) {
        is ContentBlock.Reasoning -> null // 加密的推理内容，不往网页上发
        is ContentBlock.Text -> BlockDto("text", text = b.text)
        // 图片数据可能很大，网页上只显示占位
        is ContentBlock.Image -> BlockDto("image", mediaType = b.mediaType)
        is ContentBlock.ToolUse -> BlockDto(
            "tool_use",
            toolUseId = b.id,
            name = b.name,
            text = ToolLabels.describeCall(b.name, b.input),
        )
        is ContentBlock.ToolResult -> BlockDto(
            "tool_result",
            toolUseId = b.toolUseId,
            ok = !b.isError,
            text = b.content.joinToString("\n") {
                when (it) {
                    is ContentBlock.Text -> it.text
                    is ContentBlock.Image -> "[图片]"
                    else -> ""
                }
            }.take(RESULT_TEXT_MAX),
        )
    }
}
