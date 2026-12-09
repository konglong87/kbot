package com.konglong.kbot.automation

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.konglong.kbot.core.automation.AlarmPort

/** 用系统闹钟叫醒应用。每个任务一个闹钟，靠 data 里的任务 id 区分。 */
internal class AndroidAlarmPort(private val context: Context) : AlarmPort {
    private val alarms = context.getSystemService(AlarmManager::class.java)

    override val canScheduleExact: Boolean
        get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()

    override fun set(automationId: String, atMillis: Long) {
        val pi = pending(automationId)
        if (canScheduleExact) {
            try {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
                return
            } catch (_: SecurityException) {
                // 权限刚被收回，退回不精确的。
            }
        }
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
    }

    override fun cancel(automationId: String) {
        alarms.cancel(pending(automationId))
    }

    private fun pending(automationId: String): PendingIntent {
        val intent = Intent(context, AutomationAlarmReceiver::class.java)
            .setData(Uri.parse("kbot-automation://$automationId"))
            .putExtra(AutomationAlarmReceiver.EXTRA_AUTOMATION_ID, automationId)
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
