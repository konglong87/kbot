package com.konglong.kbot.automation

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.app.Notification
import com.konglong.kbot.core.automation.NoticeKind
import com.konglong.kbot.core.automation.NoticeSink
import com.konglong.kbot.core.automation.ProactiveNotice

/** 把主动通知发成系统通知：结果类一条，等你确认的带「同意 / 拒绝」按钮；点通知本体直达对应的 session。 */
internal class SystemNoticeSink(private val context: Context) : NoticeSink {
    private val nm = context.getSystemService(NotificationManager::class.java)

    fun ensureChannels() {
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RESULT, context.getString(R.string.automation_channel_result), NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = context.getString(R.string.automation_channel_result_desc) },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_CONFIRM, context.getString(R.string.automation_channel_confirm), NotificationManager.IMPORTANCE_HIGH)
                .apply { description = context.getString(R.string.automation_channel_confirm_desc) },
        )
    }

    override fun show(notice: ProactiveNotice) {
        if (!nm.areNotificationsEnabled()) return
        val confirm = notice.kind == NoticeKind.NEEDS_CONFIRMATION
        val id = notificationId(notice.sessionId, confirm)
        val builder = Notification.Builder(context, if (confirm) CHANNEL_CONFIRM else CHANNEL_RESULT)
            .setSmallIcon(R.drawable.ic_automation_notify)
            .setContentTitle(notice.title)
            .setContentText(notice.body)
            .setStyle(Notification.BigTextStyle().bigText(notice.body))
            .setContentIntent(openSession(notice.sessionId, id))
            .setAutoCancel(true)
            .setCategory(if (confirm) Notification.CATEGORY_REMINDER else Notification.CATEGORY_STATUS)
            // 锁屏上只露一个不含内容的版本，正文（可能含第三方文字、待确认的操作）解锁后才看得到。
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion(confirm))
        if (notice.subtitle.isNotBlank()) builder.setSubText(notice.subtitle)
        val requestId = notice.confirmationId
        if (confirm && requestId != null) {
            builder.addAction(action(R.string.automation_action_approve, requestId, true, id))
            builder.addAction(action(R.string.automation_action_deny, requestId, false, id))
        }
        nm.notify(id, builder.build())
    }

    override fun dismissConfirmation(sessionId: String, confirmationId: String) {
        nm.cancel(notificationId(sessionId, confirm = true))
    }

    private fun openSession(sessionId: String, requestCode: Int): PendingIntent {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent(Intent.ACTION_MAIN).setPackage(context.packageName)
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(AutomationModule.EXTRA_SESSION_ID, sessionId)
        return PendingIntent.getActivity(context, requestCode, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun action(label: Int, requestId: String, approve: Boolean, notificationId: Int): Notification.Action {
        val intent = Intent(context, ConfirmationActionReceiver::class.java)
            .putExtra(ConfirmationActionReceiver.EXTRA_REQUEST_ID, requestId)
            .putExtra(ConfirmationActionReceiver.EXTRA_APPROVE, approve)
            .putExtra(ConfirmationActionReceiver.EXTRA_NOTIFICATION_ID, notificationId)
        val pi = PendingIntent.getBroadcast(
            context, ("$requestId:$approve").hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = Notification.Action.Builder(null, context.getString(label), pi)
        // 锁屏状态下不能直接点「同意 / 拒绝」，要先解锁。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) builder.setAuthenticationRequired(true)
        return builder.build()
    }

    private fun publicVersion(confirm: Boolean): Notification =
        Notification.Builder(context, if (confirm) CHANNEL_CONFIRM else CHANNEL_RESULT)
            .setSmallIcon(R.drawable.ic_automation_notify)
            .setContentTitle(context.getString(R.string.automation_public_title))
            .setContentText(context.getString(if (confirm) R.string.automation_public_text_confirm else R.string.automation_public_text_result))
            .build()

    private fun notificationId(sessionId: String, confirm: Boolean) = (if (confirm) "confirm:$sessionId" else "result:$sessionId").hashCode()

    private companion object {
        const val CHANNEL_RESULT = "kbot_result"
        const val CHANNEL_CONFIRM = "kbot_confirm"
    }
}
