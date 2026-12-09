package com.konglong.kbot.core.bot

import com.konglong.kbot.core.model.ProviderKind
import kotlinx.serialization.Serializable

/** bot 用哪家的哪个模型。 */
@Serializable
data class ModelRef(
    val provider: ProviderKind = ProviderKind.ANTHROPIC,
    /** 为空时用设置页里该家的默认模型。 */
    val model: String? = null,
)

/** 头像：一个 emoji 配一个底色，或者一张本地图片（应用私有目录里的文件路径）。 */
@Serializable
sealed interface Avatar {
    @Serializable
    data class Emoji(val emoji: String, val backgroundArgb: Long) : Avatar

    @Serializable
    data class Image(val localPath: String) : Avatar
}

/**
 * bot 配置，一等公民。之后的记忆、技能会以新字段加进来。
 * [persona] 是人设（会拼进系统提示词），[tone] 是说话语气的简短描述，[greeting] 是新 session 的开场白。
 */
@Serializable
data class BotConfig(
    val id: String,
    val name: String,
    val avatar: Avatar,
    val persona: String,
    val tone: String = "",
    val greeting: String = "",
    val model: ModelRef = ModelRef(),
    val enabledToolGroups: Set<String> = emptySet(),
    /** 挂在这个 bot 上的技能 id。 */
    val skillIds: Set<String> = emptySet(),
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
)
