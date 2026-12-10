package com.konglong.kbot.remote.platform

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import com.konglong.kbot.remote.R

/**
 * 遥控服务开着期间的前台服务：只负责保活（通知、Wi‑Fi 锁、CPU 锁），服务本身跑在 [com.konglong.kbot.remote.RemoteModule] 里。
 * 关掉开关或离开 Wi‑Fi 时由模块停掉它。
 */
class RemoteService : Service() {
    private var wifiLock: WifiManager.WifiLock? = null
    private var cpuLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopRequested?.invoke()
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, buildNotification(intent?.getStringExtra(EXTRA_URL).orEmpty()), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        acquireLocks()
        // 进程被杀后不自动重启：遥控默认关闭，要用户自己再打开
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wifiLock?.takeIf { it.isHeld }?.release()
        cpuLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    private fun acquireLocks() {
        if (wifiLock == null) {
            wifiLock = getSystemService(WifiManager::class.java)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "kbot:remote").apply { setReferenceCounted(false); acquire() }
        }
        if (cpuLock == null) {
            cpuLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kbot:remote").apply { setReferenceCounted(false); acquire() }
        }
    }

    private fun buildNotification(url: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.remote_channel_name), NotificationManager.IMPORTANCE_LOW),
        )
        val stop = PendingIntent.getService(
            this, 0, Intent(this, RemoteService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 1, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_remote_status)
            .setContentTitle(getString(R.string.remote_notification_title))
            .setContentText(getString(R.string.remote_notification_text, url))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.remote_notification_stop), stop).build())
            .build()
    }

    companion object {
        const val EXTRA_URL = "url"
        const val ACTION_STOP = "com.konglong.kbot.remote.STOP"
        private const val CHANNEL_ID = "kbot_remote"
        private const val NOTIFICATION_ID = 0x4B52

        /** 通知上的「关闭」按钮 → 通知模块停服务。由 [AndroidPlatform] 在创建时设置。 */
        @Volatile internal var stopRequested: (() -> Unit)? = null
    }
}
