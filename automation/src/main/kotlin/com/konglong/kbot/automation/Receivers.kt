package com.konglong.kbot.automation

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.konglong.kbot.core.confirm.ConfirmationDecision
import kotlinx.coroutines.launch

/** 系统闹钟响了：交给引擎触发对应的任务。 */
class AutomationAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(EXTRA_AUTOMATION_ID) ?: return
        val host = AutomationHost.current ?: return
        val pending = goAsync()
        host.scope.launch {
            try {
                host.engine.onAlarm(id)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val EXTRA_AUTOMATION_ID = "com.konglong.kbot.automation.extra.AUTOMATION_ID"
    }
}

/** 开机、应用更新、改了系统时间或时区、精确闹钟权限变化之后，重新排期。 */
class AutomationRestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val host = AutomationHost.current ?: return
        val pending = goAsync()
        host.scope.launch {
            try {
                host.engine.restore()
            } finally {
                pending.finish()
            }
        }
    }
}

/** 通知上的「同意 / 拒绝」按钮。 */
class ConfirmationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val requestId = intent.getStringExtra(EXTRA_REQUEST_ID) ?: return
        val decision = if (intent.getBooleanExtra(EXTRA_APPROVE, false)) ConfirmationDecision.APPROVED else ConfirmationDecision.DENIED
        AutomationHost.current?.runtime?.invoke()?.resolveConfirmation(requestId, decision)
        context.getSystemService(NotificationManager::class.java).cancel(intent.getIntExtra(EXTRA_NOTIFICATION_ID, 0))
    }

    companion object {
        const val EXTRA_REQUEST_ID = "com.konglong.kbot.automation.extra.REQUEST_ID"
        const val EXTRA_APPROVE = "com.konglong.kbot.automation.extra.APPROVE"
        const val EXTRA_NOTIFICATION_ID = "com.konglong.kbot.automation.extra.NOTIFICATION_ID"
    }
}
