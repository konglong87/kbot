package com.konglong.kbot.ui.bots

import androidx.annotation.StringRes
import com.konglong.kbot.R
import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.bot.ModelRef
import com.konglong.kbot.core.model.ProviderKind
import com.konglong.kbot.core.tool.ToolGroups

/** 角色卡里正在编辑的内容，保存前都只存在这里。 */
data class BotDraft(
    val name: String = "",
    val avatar: Avatar = Avatar.Emoji(AvatarPresets.emojis.first(), AvatarPresets.colors.first()),
    val persona: String = "",
    val tone: String = "",
    val greeting: String = "",
    val provider: ProviderKind = ProviderKind.ANTHROPIC,
    /** 空白表示用设置页里该家的默认模型。 */
    val modelName: String = "",
    val toolGroups: Set<String> = emptySet(),
    val skillIds: Set<String> = emptySet(),
) {
    val canSave: Boolean get() = name.isNotBlank()

    fun toConfig(id: String, createdAtMillis: Long, nowMillis: Long) = BotConfig(
        id = id,
        name = name.trim(),
        avatar = avatar,
        persona = persona.trim(),
        tone = tone.trim(),
        greeting = greeting.trim(),
        model = ModelRef(provider, modelName.trim().ifEmpty { null }),
        enabledToolGroups = toolGroups,
        skillIds = skillIds,
        createdAtMillis = createdAtMillis,
        updatedAtMillis = nowMillis,
    )
}

fun BotConfig.toDraft() = BotDraft(
    name = name,
    avatar = avatar,
    persona = persona,
    tone = tone,
    greeting = greeting,
    provider = model.provider,
    modelName = model.model.orEmpty(),
    toolGroups = enabledToolGroups,
    skillIds = skillIds,
)

object AvatarPresets {
    val emojis = listOf(
        "🙂", "🤖", "🦊", "🐙", "🐱", "🐼", "🦉", "🐢", "🦄",
        "🧙", "🧑‍🚀", "🧑‍🍳", "🎭", "🪐", "🌵", "🍵", "🔧", "📱",
    )

    val colors = listOf(
        0xFFE0709AL, 0xFFD9502FL, 0xFFE8833AL, 0xFFD4A72CL, 0xFF7BAE7FL, 0xFF2A9D8FL,
        0xFF4F8EF7L, 0xFF557A95L, 0xFF6A4C93L, 0xFF3A3F8FL, 0xFF6B4E3DL, 0xFF6C757DL,
    )
}

/** 工具组在界面上怎么显示。以后加新组，只需要在这里加一行和对应字符串。 */
data class ToolGroupInfo(val id: String, @StringRes val title: Int, @StringRes val summary: Int)

val KnownToolGroups = listOf(
    ToolGroupInfo(ToolGroups.PHONE, R.string.tool_group_phone_title, R.string.tool_group_phone_summary),
    ToolGroupInfo(ToolGroups.MEMORY, R.string.tool_group_memory_title, R.string.tool_group_memory_summary),
    ToolGroupInfo(ToolGroups.SKILLS, R.string.tool_group_skills_title, R.string.tool_group_skills_summary),
    ToolGroupInfo(ToolGroups.SCHEDULE, R.string.tool_group_schedule_title, R.string.tool_group_schedule_summary),
)

@StringRes
fun ProviderKind.labelRes(): Int = when (this) {
    ProviderKind.ANTHROPIC -> R.string.provider_anthropic
    ProviderKind.OPENAI -> R.string.provider_openai
    ProviderKind.OPENAI_COMPATIBLE -> R.string.provider_openai_compatible
    ProviderKind.FAKE -> R.string.provider_fake
}
