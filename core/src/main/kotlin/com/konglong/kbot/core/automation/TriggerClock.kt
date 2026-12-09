package com.konglong.kbot.core.automation

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** 间隔触发的下限，系统对太频繁的唤醒本来也不保证准时。 */
const val MIN_INTERVAL_MINUTES = 15

/**
 * 按触发条件和时区算「下一次什么时候」。纯函数，所有时间都是毫秒时间戳。
 *
 * 夏令时：本地时间落在「跳过去的那一小时」里，会顺延到跳完之后的同一刻（Java 的 [ZonedDateTime.of] 行为）；
 * 落在「重复的那一小时」里取先出现的那次。所以每天只会触发一次，不会漏也不会连发。
 */
object TriggerClock {
    /**
     * [afterMillis] 之后（严格晚于）的下一次触发时间。
     * 一次性触发已经过去、或者是靠通知/任务进度触发的，返回 null。
     */
    fun nextRun(trigger: Trigger, afterMillis: Long, zone: ZoneId): Long? = when (trigger) {
        is Trigger.At -> trigger.epochMillis.takeIf { it > afterMillis }
        is Trigger.Daily -> nextWeekly(DayOfWeek.entries.toSet(), trigger.hour, trigger.minute, afterMillis, zone)
        is Trigger.Weekly -> nextWeekly(
            trigger.daysOfWeek.mapNotNull { d -> DayOfWeek.entries.firstOrNull { it.value == d } }.toSet(),
            trigger.hour, trigger.minute, afterMillis, zone,
        )
        is Trigger.Interval -> afterMillis + trigger.minutes.coerceAtLeast(MIN_INTERVAL_MINUTES) * 60_000L
        is Trigger.OnNotification, is Trigger.OnSessionFinished -> null
    }

    /** 是不是靠系统闹钟触发的那几种。 */
    fun isTimeBased(trigger: Trigger): Boolean =
        trigger is Trigger.At || trigger is Trigger.Daily || trigger is Trigger.Weekly || trigger is Trigger.Interval

    private fun nextWeekly(days: Set<DayOfWeek>, hour: Int, minute: Int, afterMillis: Long, zone: ZoneId): Long? {
        if (days.isEmpty() || hour !in 0..23 || minute !in 0..59) return null
        val time = LocalTime.of(hour, minute)
        val start: LocalDate = Instant.ofEpochMilli(afterMillis).atZone(zone).toLocalDate()
        // 8 天里一定能碰到每个星期几；多看一天是为了「今天已经过了、下周同一天」的情况。
        for (offset in 0L..8L) {
            val date = start.plusDays(offset)
            if (date.dayOfWeek !in days) continue
            val candidate = ZonedDateTime.of(date, time, zone).toInstant().toEpochMilli()
            if (candidate > afterMillis) return candidate
        }
        return null
    }

    /**
     * 参数不合法时返回一句给用户（或模型）看的话，合法返回 null。
     * [nowMillis] 用来判断一次性时间是不是已经过去。
     */
    fun validate(trigger: Trigger, nowMillis: Long): String? = when (trigger) {
        is Trigger.At -> if (trigger.epochMillis <= nowMillis) "这个时间已经过去了，请选一个以后的时间。" else null
        is Trigger.Daily -> timeError(trigger.hour, trigger.minute)
        is Trigger.Weekly -> when {
            trigger.daysOfWeek.isEmpty() -> "至少选一个星期几。"
            trigger.daysOfWeek.any { it !in 1..7 } -> "星期几要用 1 到 7（1 是周一，7 是周日）。"
            else -> timeError(trigger.hour, trigger.minute)
        }
        is Trigger.Interval -> if (trigger.minutes < MIN_INTERVAL_MINUTES) "间隔不能少于 $MIN_INTERVAL_MINUTES 分钟。" else null
        is Trigger.OnNotification, is Trigger.OnSessionFinished -> null
    }

    private fun timeError(hour: Int, minute: Int): String? =
        if (hour !in 0..23 || minute !in 0..59) "时间不对：小时要在 0 到 23，分钟要在 0 到 59。" else null
}

/**
 * 手机关机、没电或进程被杀导致错过了点之后，开机恢复时要不要补跑一次。
 * 错过得太久就不补了（比如早上 8 点的提醒到晚上才开机），直接排下一次。
 */
object MissedRunPolicy {
    const val ONCE_GRACE_MILLIS = 6 * 3_600_000L
    const val RECURRING_GRACE_MILLIS = 30 * 60_000L

    fun shouldCatchUp(automation: Automation, nowMillis: Long): Boolean {
        if (!automation.enabled) return false
        val due = automation.nextRunAtMillis ?: return false
        if (due > nowMillis) return false
        val late = nowMillis - due
        return when (automation.trigger) {
            is Trigger.At -> automation.lastRunAtMillis == null && late <= ONCE_GRACE_MILLIS
            is Trigger.Daily, is Trigger.Weekly, is Trigger.Interval ->
                (automation.lastRunAtMillis ?: 0L) < due && late <= RECURRING_GRACE_MILLIS
            is Trigger.OnNotification, is Trigger.OnSessionFinished -> false
        }
    }
}
