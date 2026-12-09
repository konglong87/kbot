package com.konglong.kbot.ui.sessions

import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** 列表右侧的时间标签：刚刚 / N 分钟前 / 当天的时分 / 昨天 / 月日 / 跨年带年份。 */
internal fun formatSessionTime(nowMillis: Long, thenMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val diff = nowMillis - thenMillis
    if (diff < 60_000L) return "刚刚"
    if (diff < 3_600_000L) return "${diff / 60_000L}分钟前"
    val now = Instant.ofEpochMilli(nowMillis).atZone(zone)
    val then = Instant.ofEpochMilli(thenMillis).atZone(zone)
    return when {
        ChronoUnit.DAYS.between(then.toLocalDate(), now.toLocalDate()) == 0L -> "%02d:%02d".format(then.hour, then.minute)
        ChronoUnit.DAYS.between(then.toLocalDate(), now.toLocalDate()) == 1L -> "昨天"
        then.year == now.year -> "${then.monthValue}月${then.dayOfMonth}日"
        else -> "${then.year}年${then.monthValue}月${then.dayOfMonth}日"
    }
}
