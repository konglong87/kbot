package com.konglong.kbot.bubble

import android.content.Context
import android.content.Intent
import com.konglong.kbot.MainActivity
import com.konglong.kbot.core.confirm.ConfirmationDecision
import com.konglong.kbot.core.event.EventBus
import com.konglong.kbot.core.repo.BotRepository
import com.konglong.kbot.core.repo.SessionQuery
import com.konglong.kbot.core.repo.SessionRepository
import com.konglong.kbot.core.session.SessionRuntime
import com.konglong.kbot.core.session.UserTurn
import com.konglong.kbot.device.bubble.BubbleBot
import com.konglong.kbot.device.bubble.BubbleBridge
import com.konglong.kbot.device.bubble.BubbleSession
import com.konglong.kbot.ui.dashboard.LiveSessionTracker
import com.konglong.kbot.ui.sessions.SessionListViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CancellationException

/**
 * 悬浮球的桥：把仓库、运行时、事件接给 :device 的悬浮球。构造函数不要改。
 *
 * 自己持有一份 [tracker]（应用级，一直在收事件），悬浮球和任务看板共用它。
 */
class AppBubbleBridge(
    private val context: Context,
    private val bots: BotRepository,
    private val sessions: SessionRepository,
    events: EventBus,
    private val runtime: () -> SessionRuntime,
) : BubbleBridge {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** 每个在跑的 session 做到哪一步、有没有待确认的请求。 */
    val tracker = LiveSessionTracker().also { it.attach(scope, events) }

    // 「最近结束」的窗口会随时间滑动，所以隔一阵重算一次
    private val tick: Flow<Long> = flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(TICK_MILLIS)
        }
    }

    override val activeSessions: Flow<List<BubbleSession>> =
        combine(sessions.observe(SessionQuery()), bots.observeAll(), tracker.live, tick) { s, b, live, now ->
            BubbleSessionPlanner.build(s, b, live, now)
        }

    override val availableBots: Flow<List<BubbleBot>> =
        bots.observeAll().map { list -> list.map { BubbleBot(it.id, it.name, it.avatar) } }

    override suspend fun send(sessionId: String, text: String): Boolean = deliver(sessionId, text)

    override suspend fun startNew(botId: String, text: String): String? {
        if (bots.get(botId) == null) return null
        val session = sessions.create(botId, SessionListViewModel.DEFAULT_TITLE)
        return if (deliver(session.id, text)) session.id else null
    }

    override fun stop(sessionId: String) = runtime().stop(sessionId)

    override fun resolveConfirmation(requestId: String, approved: Boolean) {
        runtime().resolveConfirmation(requestId, if (approved) ConfirmationDecision.APPROVED else ConfirmationDecision.DENIED)
    }

    override fun openInApp(sessionId: String) {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_OPEN_SESSION_ID, sessionId)
        runCatching { context.startActivity(intent) }
    }

    private suspend fun deliver(sessionId: String, text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        return try {
            runtime().send(sessionId, UserTurn(trimmed))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        /** 带上它启动 MainActivity，就跳到这个 session 的聊天页。值是 session id。 */
        const val EXTRA_OPEN_SESSION_ID = "com.konglong.kbot.extra.OPEN_SESSION_ID"
        private const val TICK_MILLIS = 60_000L
    }
}
