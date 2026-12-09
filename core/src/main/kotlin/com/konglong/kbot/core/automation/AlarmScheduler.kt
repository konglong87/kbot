package com.konglong.kbot.core.automation

import java.time.ZoneId

/** 系统闹钟的一层薄封装，由 :automation 用 AlarmManager 实现；core 里只依赖这个接口，方便在电脑上测。 */
interface AlarmPort {
    /** 有没有精确闹钟权限。没有时 [set] 会退回不精确的闹钟，界面上要提示用户。 */
    val canScheduleExact: Boolean

    /** 在 [atMillis] 叫醒应用并通知引擎触发 [automationId]；同一个任务重复设置会覆盖之前的。 */
    fun set(automationId: String, atMillis: Long)

    fun cancel(automationId: String)
}

/**
 * 排期：按触发条件算出下次时间，写回仓库（界面显示用），再交给闹钟。
 * 靠通知、任务进度触发的任务不用闹钟，下次时间留空。
 */
class AlarmBackedScheduler(
    private val repo: AutomationRepository,
    private val alarms: AlarmPort,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) : AutomationScheduler {

    override suspend fun reschedule(automation: Automation): Long? {
        // 以仓库里最新的为准，免得覆盖掉同时发生的「刚跑完」「被停用」。
        val current = repo.get(automation.id) ?: automation
        val now = clock()
        // 间隔任务的下次时间已经排在未来就保留：每次启动都重算的话，频繁重启会让它永远等不到点。
        val keep = current.enabled && current.trigger is Trigger.Interval && (current.nextRunAtMillis ?: 0L) > now
        val next = when {
            !current.enabled -> null
            keep -> current.nextRunAtMillis
            else -> TriggerClock.nextRun(current.trigger, now, zone())
        }
        if (next != null) alarms.set(current.id, next) else alarms.cancel(current.id)
        if (current.nextRunAtMillis != next) repo.upsert(current.copy(nextRunAtMillis = next))
        return next
    }

    override suspend fun cancel(automationId: String) {
        alarms.cancel(automationId)
    }
}
