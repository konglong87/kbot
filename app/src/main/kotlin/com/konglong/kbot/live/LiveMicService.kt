package com.konglong.kbot.live

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import com.konglong.kbot.KbotApp
import com.konglong.kbot.R

/** 只有从可见页面明确选择「带语音」才启动；不自动录音，不在进程被杀后重启。 */
class LiveMicService : Service() {
    private val host get() = (application as KbotApp).container.live
    private var token: String? = null
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == EXIT) {
            host.end()
            stopSelf()
            return START_NOT_STICKY
        }
        val id = intent?.getStringExtra(TOKEN)
        try {
            startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            if (id == null || !host.ready(id, true)) stopSelf(startId) else token = id
        } catch (e: RuntimeException) {
            Log.w(TAG, "mic=foreground_denied type=${e.javaClass.simpleName}")
            if (id != null) host.ready(id, false)
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        token?.let(host::micLost)
        super.onDestroy()
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "KBot Live", NotificationManager.IMPORTANCE_LOW))
        val exit = PendingIntent.getService(this, ID, Intent(this, LiveMicService::class.java).setAction(EXIT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let { PendingIntent.getActivity(this, ID, it, PendingIntent.FLAG_IMMUTABLE) }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("KBot Live · 实时会话")
            .setContentText("麦克风服务运行中。点「退出 Live」挂断并停止屏幕共享。")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "退出 Live", exit).build())
            .build()
    }

    companion object {
        const val TOKEN = "live_token"
        private const val CHANNEL = "live_mic"
        private const val ID = 7312
        private const val EXIT = "com.konglong.kbot.live.EXIT"
    }
}
