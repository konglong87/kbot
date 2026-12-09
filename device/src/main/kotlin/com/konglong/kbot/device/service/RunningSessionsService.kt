package com.konglong.kbot.device.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.konglong.kbot.device.DeviceHub
import com.konglong.kbot.device.R
import com.konglong.kbot.device.overlay.SessionStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * 有 session 在运行时保持进程存活的前台服务。通知里显示运行中的任务数，带「全部停止」；
 * 全部停下后自己关掉。
 */
class RunningSessionsService : Service() {
    private var scope: CoroutineScope? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 被系统要求以前台服务启动后必须尽快 startForeground，所以不管现在有没有任务都先挂上通知
        goForeground(DeviceHub.statuses.value)
        if (intent?.action == ACTION_STOP_ALL) {
            DeviceHub.statuses.value.forEach { DeviceHub.stopSession(it.sessionId) }
        }
        if (scope == null) {
            val s = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            scope = s
            s.launch {
                DeviceHub.statuses.drop(1).collect { list ->
                    if (list.isEmpty()) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        notificationManager().notify(NOTIFICATION_ID, buildNotification(list))
                    }
                }
            }
        }
        if (DeviceHub.statuses.value.isEmpty()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope?.cancel()
        scope = null
        super.onDestroy()
    }

    private fun goForeground(list: List<SessionStatus>) {
        val n = buildNotification(list)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
    }

    private fun notificationManager() = getSystemService(NotificationManager::class.java)

    private fun buildNotification(list: List<SessionStatus>): Notification {
        val nm = notificationManager()
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.device_notif_channel), NotificationManager.IMPORTANCE_LOW),
            )
        }
        val stopAll = PendingIntent.getService(
            this, 0,
            Intent(this, RunningSessionsService::class.java).setAction(ACTION_STOP_ALL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 1, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val detail = list.firstOrNull()?.let { s ->
            listOfNotNull(s.label, s.note.takeIf { it.isNotBlank() }).joinToString(" · ")
        }.orEmpty()
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_device_status)
            .setContentTitle(getString(R.string.device_notif_title))
            .setContentText(
                getString(R.string.device_notif_count, list.size) + if (detail.isNotEmpty()) "：$detail" else "",
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, getString(R.string.device_notif_stop_all), stopAll).build())
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "kbot_running"
        private const val NOTIFICATION_ID = 4101
        private const val ACTION_STOP_ALL = "com.konglong.kbot.device.STOP_ALL"

        /** 启动前台服务。App 在后台时系统可能不让启动，忽略即可（悬浮条照样工作）。 */
        internal fun start(context: Context) {
            runCatching { context.startForegroundService(Intent(context, RunningSessionsService::class.java)) }
        }
    }
}
