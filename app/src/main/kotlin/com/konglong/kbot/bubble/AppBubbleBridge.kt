package com.konglong.kbot.bubble

import android.content.Context
import com.konglong.kbot.core.event.EventBus
import com.konglong.kbot.core.repo.BotRepository
import com.konglong.kbot.core.repo.SessionRepository
import com.konglong.kbot.core.session.SessionRuntime
import com.konglong.kbot.device.bubble.BubbleBot
import com.konglong.kbot.device.bubble.BubbleBridge
import com.konglong.kbot.device.bubble.BubbleSession
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** 悬浮球的桥：把仓库、运行时、事件接给 :device 的悬浮球。W9 实现。构造函数不要改。 */
class AppBubbleBridge(
    private val context: Context,
    private val bots: BotRepository,
    private val sessions: SessionRepository,
    private val events: EventBus,
    private val runtime: () -> SessionRuntime,
) : BubbleBridge {
    override val activeSessions: Flow<List<BubbleSession>> = flowOf(emptyList())
    override val availableBots: Flow<List<BubbleBot>> = flowOf(emptyList())
    override suspend fun send(sessionId: String, text: String): Boolean = false
    override suspend fun startNew(botId: String, text: String): String? = null
    override fun stop(sessionId: String) {}
    override fun resolveConfirmation(requestId: String, approved: Boolean) {}
    override fun openInApp(sessionId: String) {}
}
