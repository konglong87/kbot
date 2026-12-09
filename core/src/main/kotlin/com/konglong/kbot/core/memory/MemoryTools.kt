package com.konglong.kbot.core.memory

import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.session.PromptContributor
import com.konglong.kbot.core.session.Session
import com.konglong.kbot.core.tool.Tool

/** W6 实现：记住 / 回想 / 忘掉三个工具，组名 ToolGroups.MEMORY。签名不要改。 */
object MemoryTools {
    fun create(repo: MemoryRepository, clock: () -> Long = System::currentTimeMillis): List<Tool> = emptyList()
}

/** W6 实现：把置顶记忆和与最近对话相关的几条记忆拼进系统提示词。构造函数不要改。 */
class MemoryPromptContributor(
    private val repo: MemoryRepository,
    private val clock: () -> Long = System::currentTimeMillis,
) : PromptContributor {
    override suspend fun contribute(bot: BotConfig, session: Session, history: List<ChatMessage>): String? = null
}
