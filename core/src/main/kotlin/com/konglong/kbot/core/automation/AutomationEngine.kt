package com.konglong.kbot.core.automation

import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.repo.BotRepository
import com.konglong.kbot.core.repo.SessionRepository
import com.konglong.kbot.core.session.Session
import com.konglong.kbot.core.session.SessionRuntime
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.core.session.UserTurn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException

/**
 * 触发的核心：到点、收到通知、某个 session 跑完时，让 bot 带着 prompt 开始干活。
 * 不碰 Android，闹钟、通知监听、事件订阅都在 :automation 里接到这里的入口上。
 */
class AutomationEngine(
    private val automations: AutomationRepository,
    private val bots: BotRepository,
    private val sessions: SessionRepository,
    private val scheduler: AutomationScheduler,
    private val runtime: () -> SessionRuntime,
    private val ownPackage: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val chain: ChainGuard = ChainGuard(),
    /** 同一条通知规则两次触发之间至少隔多久，挡住通知刷屏。 */
    private val notificationGapMillis: Long = 60_000L,
    private val sessionFinishedGapMillis: Long = 10_000L,
) {
    private val notificationThrottle = Throttle(notificationGapMillis)
    private val finishedThrottle = Throttle(sessionFinishedGapMillis)

    /** 闹钟触发和恢复排期都会动「该跑了」的时间类任务，串行做，免得同一次被跑两遍。 */
    private val timeLock = Mutex()

    /**
     * 系统闹钟响了。过期的闹钟（任务已被删除、停用）直接忽略；
     * 闹钟把进程叫起来的同时启动恢复也会补跑同一次，所以进来之后要确认这一次还没被处理过（下次时间已经往后排了就是处理过了）。
     */
    suspend fun onAlarm(automationId: String) = timeLock.withLock {
        val a = automations.get(automationId)?.takeIf { it.enabled } ?: return@withLock
        val now = clock()
        val due = a.nextRunAtMillis
        if (due != null && due > now + DUE_SLACK_MILLIS) return@withLock
        fire(a, FireCause.Time(due ?: now))
    }

    /**
     * 收到一条通知。[readText] 只在有规则需要看内容时才会被调用，且最多一次；
     * 与任何规则都无关的通知，内容不会被读取。
     */
    suspend fun onNotification(packageName: String, appName: String, readText: () -> String) {
        val candidates = automations.listEnabled().filter { a ->
            val t = a.trigger
            t is Trigger.OnNotification && NotificationRule.matchesPackage(t, packageName, ownPackage)
        }
        if (candidates.isEmpty()) return
        var text: String? = null
        for (a in candidates) {
            val rule = a.trigger as Trigger.OnNotification
            if (NotificationRule.needsText(rule)) {
                val body = text ?: readText().also { text = it }
                if (!NotificationRule.matchesKeyword(rule, body)) continue
            }
            if (!notificationThrottle.tryAcquire(a.id, clock())) continue
            val snippet = if (NotificationRule.needsText(rule)) NotificationRule.snippet(null, text) else null
            fire(a, FireCause.Notification(appName, snippet))
        }
    }

    /** session 状态变了。只有「跑完」（COMPLETED）才可能触发「任务跑完」规则。 */
    suspend fun onStateChanged(event: KbotEvent.StateChanged) {
        if (event.to != SessionState.COMPLETED) return
        val finished = sessions.get(event.sessionId) ?: return
        for (a in automations.listEnabled()) {
            val rule = a.trigger as? Trigger.OnSessionFinished ?: continue
            if (!matches(rule, a, finished)) continue
            when (val d = chain.evaluate(a.id, finished.id)) {
                is ChainGuard.Decision.Block -> continue
                is ChainGuard.Decision.Allow -> {
                    if (!finishedThrottle.tryAcquire(a.id, clock())) continue
                    fire(a, FireCause.SessionFinished(finished.title), depth = d.depth)
                }
            }
        }
    }

    private fun matches(rule: Trigger.OnSessionFinished, a: Automation, finished: Session): Boolean =
        if (rule.sessionId != null) rule.sessionId == finished.id else a.botId == finished.botId

    /**
     * 手机重启、应用更新或每次启动之后恢复排期：错过不久的补跑一次，其余按现在重新排。
     */
    suspend fun restore() = timeLock.withLock {
        val now = clock()
        for (a in automations.listEnabled()) {
            if (!TriggerClock.isTimeBased(a.trigger)) continue
            if (MissedRunPolicy.shouldCatchUp(a, now)) fire(a, FireCause.Time(a.nextRunAtMillis ?: now))
            else scheduler.reschedule(a)
        }
    }

    /** 立刻跑一次（界面上的「现在试一下」）。不改变排期。 */
    suspend fun runNow(automationId: String): Boolean {
        val a = automations.get(automationId) ?: return false
        return dispatch(a, FireCause.Time(clock()), depth = 1)
    }

    private suspend fun fire(a: Automation, cause: FireCause, depth: Int = 1) {
        val started = dispatch(a, cause, depth)
        val now = clock()
        // 跑过了（不论成败）都要往后排：一次性的停用，周期性的排下一次。
        var latest = automations.get(a.id) ?: return
        if (started) latest = latest.copy(lastRunAtMillis = now)
        if (latest.trigger is Trigger.At && cause is FireCause.Time) latest = latest.copy(enabled = false, nextRunAtMillis = null)
        automations.upsert(latest)
        if (TriggerClock.isTimeBased(latest.trigger)) scheduler.reschedule(latest)
    }

    /** 找一个 session 把 prompt 发出去。session 忙着时改开一个新的，保证到点的事不会被悄悄吞掉。 */
    private suspend fun dispatch(a: Automation, cause: FireCause, depth: Int): Boolean {
        val bot = bots.get(a.botId) ?: return false
        val now = clock()
        val text = AutomationPrompt.build(a, cause, now, zone())
        val fixed = a.sessionId?.let { sessions.get(it) }
        try {
            if (fixed != null) {
                chain.record(fixed.id, a.id, depth)
                if (runtime().send(fixed.id, UserTurn(text))) return true
            }
            val session = sessions.create(bot.id, a.title, a.displayMode)
            chain.record(session.id, a.id, depth)
            return runtime().send(session.id, UserTurn(text))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
    }

    private companion object {
        /** 闹钟不会早响，留一点余量只是防时钟抖动。 */
        const val DUE_SLACK_MILLIS = 2_000L
    }
}
