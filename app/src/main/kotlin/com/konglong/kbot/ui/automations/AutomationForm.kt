package com.konglong.kbot.ui.automations

import com.konglong.kbot.core.automation.Automation
import com.konglong.kbot.core.automation.Trigger
import com.konglong.kbot.core.automation.TriggerClock
import com.konglong.kbot.core.session.DisplayMode
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** 编辑页上选的触发方式，和 [Trigger] 一一对应。 */
internal enum class TriggerKind { ONCE, DAILY, WEEKLY, INTERVAL, NOTIFICATION, SESSION_FINISHED }

/** 编辑页的表单状态。所有字段都是界面上直接能改的样子，保存时才换成 [Automation]。 */
internal data class AutomationForm(
    val botId: String? = null,
    val title: String = "",
    val prompt: String = "",
    val enabled: Boolean = true,
    val displayMode: DisplayMode = DisplayMode.VIRTUAL,
    val kind: TriggerKind = TriggerKind.DAILY,
    /** 「一次」用的日期；每天、每周不看它。 */
    val date: LocalDate = LocalDate.now(),
    val hour: Int = 8,
    val minute: Int = 0,
    val weekdays: Set<Int> = setOf(1, 2, 3, 4, 5),
    val intervalText: String = "60",
    /** 空表示任意应用。 */
    val notifyPackage: String = "",
    val keyword: String = "",
    /** 空表示这个 bot 的任意 session。 */
    val watchSessionId: String? = null,
) {
    /** 换成触发条件；填得不对时返回一句给用户看的话。 */
    fun toTrigger(zone: ZoneId, nowMillis: Long): TriggerResult {
        val trigger: Trigger = when (kind) {
            TriggerKind.ONCE -> Trigger.At(date.atTime(LocalTime.of(hour, minute)).atZone(zone).toInstant().toEpochMilli())
            TriggerKind.DAILY -> Trigger.Daily(hour, minute)
            TriggerKind.WEEKLY -> Trigger.Weekly(weekdays, hour, minute)
            TriggerKind.INTERVAL -> {
                val m = intervalText.trim().toIntOrNull() ?: return TriggerResult.Invalid("间隔要填一个整数（分钟）。")
                Trigger.Interval(m)
            }
            TriggerKind.NOTIFICATION -> Trigger.OnNotification(notifyPackage.trim().ifEmpty { null }, keyword.trim().ifEmpty { null })
            TriggerKind.SESSION_FINISHED -> Trigger.OnSessionFinished(watchSessionId)
        }
        TriggerClock.validate(trigger, nowMillis)?.let { return TriggerResult.Invalid(it) }
        return TriggerResult.Valid(trigger)
    }

    /** 整张表能不能保存；返回第一个问题，没问题返回 null。 */
    fun problem(zone: ZoneId, nowMillis: Long): String? = when {
        botId == null -> "先选一个 bot。"
        prompt.isBlank() -> "写一下要做的事。"
        else -> (toTrigger(zone, nowMillis) as? TriggerResult.Invalid)?.message
    }

    /** 标题没填时取要做的事的开头。 */
    fun effectiveTitle(): String = title.trim().ifEmpty { prompt.trim().lineSequence().first().take(12) }

    companion object {
        fun from(a: Automation, zone: ZoneId): AutomationForm {
            val base = AutomationForm(
                botId = a.botId, title = a.title, prompt = a.prompt, enabled = a.enabled, displayMode = a.displayMode,
            )
            return when (val t = a.trigger) {
                is Trigger.At -> {
                    val at = Instant.ofEpochMilli(t.epochMillis).atZone(zone)
                    base.copy(kind = TriggerKind.ONCE, date = at.toLocalDate(), hour = at.hour, minute = at.minute)
                }
                is Trigger.Daily -> base.copy(kind = TriggerKind.DAILY, hour = t.hour, minute = t.minute)
                is Trigger.Weekly -> base.copy(kind = TriggerKind.WEEKLY, weekdays = t.daysOfWeek, hour = t.hour, minute = t.minute)
                is Trigger.Interval -> base.copy(kind = TriggerKind.INTERVAL, intervalText = t.minutes.toString())
                is Trigger.OnNotification -> base.copy(kind = TriggerKind.NOTIFICATION, notifyPackage = t.packageName.orEmpty(), keyword = t.keyword.orEmpty())
                is Trigger.OnSessionFinished -> base.copy(kind = TriggerKind.SESSION_FINISHED, watchSessionId = t.sessionId)
            }
        }

        /** 新建时的默认值：一次性任务默认约一小时后的整点。 */
        fun fresh(botId: String?, nowMillis: Long, zone: ZoneId): AutomationForm {
            val soon = Instant.ofEpochMilli(nowMillis).atZone(zone).plusHours(1).withMinute(0)
            return AutomationForm(botId = botId, date = soon.toLocalDate(), hour = soon.hour, minute = 0)
        }
    }
}

internal sealed interface TriggerResult {
    data class Valid(val trigger: Trigger) : TriggerResult
    data class Invalid(val message: String) : TriggerResult
}

internal val INTERVAL_PRESETS = listOf(15, 30, 60, 120, 360)
