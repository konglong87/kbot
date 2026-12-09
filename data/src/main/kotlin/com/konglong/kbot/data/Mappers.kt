package com.konglong.kbot.data

import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.bot.ModelRef
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.model.ProviderKind
import com.konglong.kbot.core.model.Role
import com.konglong.kbot.core.repo.StoredMessage
import com.konglong.kbot.core.session.DisplayMode
import com.konglong.kbot.core.session.Session
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.data.db.BotEntity
import com.konglong.kbot.data.db.MessageEntity
import com.konglong.kbot.data.db.SessionEntity
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** 落库用的 JSON 配置：忽略未知字段，之后给消息和头像加字段时旧数据还能读。 */
internal val StoreJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

private val blocksSerializer = ListSerializer(ContentBlock.serializer())

internal fun encodeAvatar(avatar: Avatar): String = StoreJson.encodeToString(Avatar.serializer(), avatar)

internal fun decodeAvatar(json: String): Avatar = StoreJson.decodeFromString(Avatar.serializer(), json)

internal fun encodeBlocks(blocks: List<ContentBlock>): String = StoreJson.encodeToString(blocksSerializer, blocks)

internal fun decodeBlocks(json: String): List<ContentBlock> = StoreJson.decodeFromString(blocksSerializer, json)

/** 工具组在库里存成逗号分隔、排好序的字符串，保证同一组合总是同一个值。 */
internal fun encodeToolGroups(groups: Set<String>): String = groups.map { it.trim() }.filter { it.isNotEmpty() }.toSortedSet().joinToString(",")

internal fun decodeToolGroups(raw: String): Set<String> = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()

/** 库里存了不认识的枚举名（比如以后降级装旧版本）时用兜底值，而不是让整个列表读不出来。 */
private inline fun <reified E : Enum<E>> enumOr(name: String, fallback: E): E =
    enumValues<E>().firstOrNull { it.name == name } ?: fallback

internal fun BotConfig.toEntity() = BotEntity(
    id = id,
    name = name,
    avatarJson = encodeAvatar(avatar),
    persona = persona,
    tone = tone,
    greeting = greeting,
    provider = model.provider.name,
    model = model.model,
    toolGroups = encodeToolGroups(enabledToolGroups),
    skillIds = encodeToolGroups(skillIds),
    createdAt = createdAtMillis,
    updatedAt = updatedAtMillis,
)

internal fun BotEntity.toDomain() = BotConfig(
    id = id,
    name = name,
    avatar = decodeAvatar(avatarJson),
    persona = persona,
    tone = tone,
    greeting = greeting,
    model = ModelRef(enumOr(provider, ProviderKind.ANTHROPIC), model),
    enabledToolGroups = decodeToolGroups(toolGroups),
    skillIds = decodeToolGroups(skillIds),
    createdAtMillis = createdAt,
    updatedAtMillis = updatedAt,
)

internal fun Session.toEntity() = SessionEntity(
    id = id,
    botId = botId,
    title = title,
    state = state.name,
    displayMode = displayMode.name,
    pinned = pinned,
    archived = archived,
    lastPreview = lastPreview,
    lastError = lastError,
    createdAt = createdAtMillis,
    updatedAt = updatedAtMillis,
)

internal fun SessionEntity.toDomain() = Session(
    id = id,
    botId = botId,
    title = title,
    state = enumOr(state, SessionState.IDLE),
    displayMode = enumOr(displayMode, DisplayMode.MAIN),
    pinned = pinned,
    archived = archived,
    lastPreview = lastPreview,
    lastError = lastError,
    createdAtMillis = createdAt,
    updatedAtMillis = updatedAt,
)

internal fun ChatMessage.toEntity(sessionId: String, createdAt: Long) = MessageEntity(
    sessionId = sessionId,
    seq = 0,
    role = role.name,
    contentJson = encodeBlocks(content),
    createdAt = createdAt,
)

internal fun MessageEntity.toChatMessage() = ChatMessage(enumOr(role, Role.USER), decodeBlocks(contentJson))

internal fun MessageEntity.toStored() = StoredMessage(
    id = id,
    sessionId = sessionId,
    seq = seq,
    message = toChatMessage(),
    createdAtMillis = createdAt,
)
