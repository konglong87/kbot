package com.konglong.kbot.core.skill

import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.session.PromptContributor
import com.konglong.kbot.core.session.Session
import com.konglong.kbot.core.tool.Tool

/** W7 实现：读取技能全文的工具，组名 ToolGroups.SKILLS。签名不要改。 */
object SkillTools {
    fun create(repo: SkillRepository, bots: com.konglong.kbot.core.repo.BotRepository): List<Tool> = emptyList()
}

/** W7 实现：列出 bot 挂着的技能（名字 + 简介）拼进系统提示词。构造函数不要改。 */
class SkillPromptContributor(private val repo: SkillRepository) : PromptContributor {
    override suspend fun contribute(bot: BotConfig, session: Session, history: List<ChatMessage>): String? = null
}
