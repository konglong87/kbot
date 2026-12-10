package com.konglong.kbot.bubble

import com.konglong.kbot.core.session.DisplayMode
import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.session.Session
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.device.bubble.BubbleSession
import com.konglong.kbot.ui.dashboard.LiveInfo

/**
 * 决定悬浮面板里列出哪些 session、按什么顺序、各显示一句什么话。纯函数。
 * 顺序：等你确认的 → 运行中的 → 最近结束或停下的（这些是「接着聊」的候选）。
 */
object BubbleSessionPlanner {
    const val RECENT_MILLIS = 30 * 60 * 1000L
    const val MAX_FINISHED = 3

    private val UnknownAvatar = Avatar.Emoji("🤖", 0xFF9E9E9E)

    fun build(sessions: List<Session>, bots: List<BotConfig>, live: Map<String, LiveInfo>, nowMillis: Long): List<BubbleSession> {
        val botById = bots.associateBy { it.id }
        val visible = sessions.filter { !it.archived }
        val awaiting = visible.filter { it.state == SessionState.AWAITING_CONFIRMATION }.sortedBy { it.updatedAtMillis }
        val running = visible.filter { it.state == SessionState.RUNNING }.sortedByDescending { it.createdAtMillis }
        val finished = visible
            .filter { isRecentFinished(it, nowMillis) }
            .sortedByDescending { it.updatedAtMillis }
            .take(MAX_FINISHED)
        return (awaiting + running + finished).map { s ->
            val info = live[s.id]
            val bot = botById[s.botId]
            BubbleSession(
                sessionId = s.id,
                botName = bot?.name.orEmpty(),
                avatar = bot?.avatar ?: UnknownAvatar,
                title = s.title,
                state = s.state,
                note = noteOf(s, info),
                pendingConfirmationId = info?.confirmation?.id.takeIf { s.state == SessionState.AWAITING_CONFIRMATION },
                pendingConfirmation = info?.confirmation?.summary.takeIf { s.state == SessionState.AWAITING_CONFIRMATION },
                usesMainScreen = s.displayMode == DisplayMode.MAIN,
            )
        }
    }

    private fun isRecentFinished(s: Session, now: Long): Boolean {
        if (now - s.updatedAtMillis > RECENT_MILLIS) return false
        return when (s.state) {
            SessionState.COMPLETED, SessionState.FAILED -> true
            // 停下的 session 也能接着聊，但还没说过话的空 session 不列出来
            SessionState.IDLE -> s.lastPreview.isNotBlank()
            else -> false
        }
    }

    private fun noteOf(s: Session, info: LiveInfo?): String = when (s.state) {
        SessionState.RUNNING, SessionState.AWAITING_CONFIRMATION -> info?.note?.takeIf { it.isNotBlank() } ?: s.lastPreview
        SessionState.FAILED -> s.lastError ?: s.lastPreview
        else -> s.lastPreview
    }
}
