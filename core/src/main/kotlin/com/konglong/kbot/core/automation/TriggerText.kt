package com.konglong.kbot.core.automation

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** 把触发条件和时间说成人话，界面和模型工具共用。 */
object TriggerText {
    private val weekNames = mapOf(1 to "周一", 2 to "周二", 3 to "周三", 4 to "周四", 5 to "周五", 6 to "周六", 7 to "周日")

    fun describe(trigger: Trigger, nowMillis: Long, zone: ZoneId, appLabel: (String) -> String = { it }): String = when (trigger) {
        is Trigger.At -> "一次：" + dateTime(trigger.epochMillis, nowMillis, zone)
        is Trigger.Daily -> "每天 ${clock(trigger.hour, trigger.minute)}"
        is Trigger.Weekly -> {
            val all = trigger.daysOfWeek.sorted()
            val label = when (all) {
                listOf(1, 2, 3, 4, 5) -> "工作日"
                listOf(6, 7) -> "周末"
                else -> all.joinToString("、") { weekNames[it] ?: "?" }
            }
            "每$label ${clock(trigger.hour, trigger.minute)}"
        }
        is Trigger.Interval -> every(trigger.minutes.coerceAtLeast(MIN_INTERVAL_MINUTES))
        is Trigger.OnNotification -> {
            val app = trigger.packageName?.takeIf { it.isNotBlank() }?.let(appLabel) ?: "任意应用"
            val key = trigger.keyword?.takeIf { it.isNotBlank() }
            if (key == null) "收到「$app」的通知时" else "收到「$app」含「$key」的通知时"
        }
        is Trigger.OnSessionFinished ->
            if (trigger.sessionId == null) "这个 bot 的任务跑完时" else "指定的任务跑完时"
    }

    /** 今天 / 明天 / 月日 + 时分；跨年带年份。 */
    fun dateTime(millis: Long, nowMillis: Long, zone: ZoneId): String {
        val t = Instant.ofEpochMilli(millis).atZone(zone)
        val today: LocalDate = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val day = when (ChronoUnit.DAYS.between(today, t.toLocalDate())) {
            0L -> "今天"
            1L -> "明天"
            2L -> "后天"
            else -> if (t.year == today.year) "${t.monthValue}月${t.dayOfMonth}日" else "${t.year}年${t.monthValue}月${t.dayOfMonth}日"
        }
        return "$day ${weekNames[t.dayOfWeek.value]} ${clock(t.hour, t.minute)}"
    }

    private fun clock(hour: Int, minute: Int) = "%02d:%02d".format(hour, minute)

    private fun every(minutes: Int): String = when {
        minutes % 60 == 0 -> "每隔 ${minutes / 60} 小时"
        else -> "每隔 $minutes 分钟"
    }
}
