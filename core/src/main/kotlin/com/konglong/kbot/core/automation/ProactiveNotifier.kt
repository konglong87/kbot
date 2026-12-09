package com.konglong.kbot.core.automation

import com.konglong.kbot.core.event.EventBus
import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.repo.BotRepository
import com.konglong.kbot.core.repo.SessionRepository
import com.konglong.kbot.core.session.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

enum class NoticeKind { COMPLETED, FAILED, NEEDS_CONFIRMATION }

/** 要发给用户的一条主动通知。点开直达 [sessionId]；[confirmationId] 不为空时通知上带「同意 / 拒绝」。 */
data class ProactiveNotice(
    val kind: NoticeKind,
    val sessionId: String,
    val title: String,
    val body: String,
    val subtitle: String = "",
    val confirmationId: String? = null,
)

/** 真正把通知发出去（或撤掉）的一方，由 :automation 用系统通知实现。 */
interface NoticeSink {
    fun show(notice: ProactiveNotice)

    /** 确认已经在别处回答了（比如用户回到应用里点了），撤掉对应的通知。 */
    fun dismissConfirmation(sessionId: String, confirmationId: String)
}

/** 通知的频率控制：同一个 session 同一种通知短时间内只发一次；结果类通知在一个时间窗内总数有上限。 */
class NoticeLimiter(
    private val sameKeyGapMillis: Long = 30_000L,
    private val windowMillis: Long = 5 * 60_000L,
    private val maxResultsPerWindow: Int = 6,
) {
    private val lastByKey = HashMap<String, Long>()
    private val resultTimes = ArrayDeque<Long>()

    fun allow(notice: ProactiveNotice, nowMillis: Long): Boolean = synchronized(this) {
        val key = "${notice.kind}:${notice.confirmationId ?: notice.sessionId}"
        val prev = lastByKey[key]
        if (prev != null && nowMillis - prev in 0 until sameKeyGapMillis) return false
        // 等你确认的通知用户必须看到，不受总数限制，只受上面的去重约束。
        if (notice.kind != NoticeKind.NEEDS_CONFIRMATION) {
            while (resultTimes.isNotEmpty() && nowMillis - resultTimes.first() > windowMillis) resultTimes.removeFirst()
            if (resultTimes.size >= maxResultsPerWindow) return false
            resultTimes.addLast(nowMillis)
        }
        lastByKey[key] = nowMillis
        if (lastByKey.size > 256) lastByKey.entries.removeIf { nowMillis - it.value > windowMillis }
        true
    }
}

/**
 * 任何 session（不只是自动任务）在 kbot 不在前台时跑完、失败或者等用户确认，都主动发一条通知。
 * 用户正在看着 kbot 的时候不打扰。
 */
class ProactiveNotifier(
    private val events: EventBus,
    private val sessions: SessionRepository,
    private val bots: BotRepository,
    private val sink: NoticeSink,
    private val isForeground: () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    private val limiter: NoticeLimiter = NoticeLimiter(),
) {
    fun start(scope: CoroutineScope): Job = scope.launch {
        events.events.collect { event ->
            try {
                handle(event)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 通知发不出去不能拖垮事件订阅。
            }
        }
    }

    internal suspend fun handle(event: KbotEvent) {
        when (event) {
            is KbotEvent.StateChanged -> when (event.to) {
                SessionState.COMPLETED -> notifyResult(event.sessionId, NoticeKind.COMPLETED)
                SessionState.FAILED -> notifyResult(event.sessionId, NoticeKind.FAILED)
                else -> Unit
            }
            is KbotEvent.ConfirmationRequested -> notifyConfirmation(event)
            is KbotEvent.ConfirmationResolved -> sink.dismissConfirmation(event.sessionId, event.requestId)
            else -> Unit
        }
    }

    private suspend fun notifyResult(sessionId: String, kind: NoticeKind) {
        if (isForeground()) return
        val session = sessions.get(sessionId) ?: return
        val botName = bots.get(session.botId)?.name ?: "kbot"
        val notice = when (kind) {
            NoticeKind.COMPLETED -> ProactiveNotice(
                kind, sessionId, "$botName 办完了",
                session.lastPreview.ifBlank { "任务已完成，点开看看结果。" }, session.title,
            )
            else -> ProactiveNotice(
                kind, sessionId, "$botName 没办成",
                session.lastError?.takeIf { it.isNotBlank() } ?: "任务没能完成，点开看看原因。", session.title,
            )
        }
        if (limiter.allow(notice, clock())) sink.show(notice)
    }

    private suspend fun notifyConfirmation(event: KbotEvent.ConfirmationRequested) {
        if (isForeground()) return
        val req = event.request
        val session = sessions.get(req.sessionId)
        val botName = session?.let { bots.get(it.botId)?.name } ?: "kbot"
        val notice = ProactiveNotice(
            NoticeKind.NEEDS_CONFIRMATION, req.sessionId, "$botName 等你确认", req.summary,
            session?.title.orEmpty(), confirmationId = req.id,
        )
        if (limiter.allow(notice, clock())) sink.show(notice)
    }
}
