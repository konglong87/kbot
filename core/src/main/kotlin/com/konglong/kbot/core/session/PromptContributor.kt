package com.konglong.kbot.core.session

import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.model.ChatMessage

/**
 * 往系统提示词里追加一段上下文（相关记忆、可用技能等）。返回 null 或空串表示这次不加。
 * 每轮运行开始时按顺序调用一次；出错时运行时会跳过它，不影响这一轮。
 */
fun interface PromptContributor {
    /**
     * 这个 bot 每一轮都一样的那部分，放在系统提示词前面，模型服务可以缓存它。
     * 随对话、时间变化的内容不能放这里，放进来会让后面的缓存全部失效。
     */
    suspend fun contributeStable(bot: BotConfig, session: Session): String? = null

    /** 随对话变化的那部分，放在系统提示词最后。 */
    suspend fun contribute(bot: BotConfig, session: Session, history: List<ChatMessage>): String?
}
