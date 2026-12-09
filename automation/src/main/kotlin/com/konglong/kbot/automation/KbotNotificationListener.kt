package com.konglong.kbot.automation

import android.app.Notification
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.launch

/**
 * 通知触发的耳朵。用户要在系统设置里手动授权。
 * 这里只把包名交给引擎；通知的标题和正文只有在某条规则带关键词、需要比对时才会被读取，读到的内容不落库。
 */
class KbotNotificationListener : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val host = AutomationHost.current ?: return
        if (sbn.packageName == packageName) return
        val n = sbn.notification
        // 常驻通知（音乐播放器、下载进度）和分组汇总条不是「新来的通知」。
        if (n.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_GROUP_SUMMARY) != 0) return
        val pkg = sbn.packageName
        host.scope.launch {
            host.engine.onNotification(pkg, labelOf(pkg)) { textOf(n) }
        }
    }

    private fun labelOf(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        pkg
    }

    private fun textOf(n: Notification): String {
        val e = n.extras
        return listOfNotNull(
            e.getCharSequence(Notification.EXTRA_TITLE),
            e.getCharSequence(Notification.EXTRA_TEXT),
            e.getCharSequence(Notification.EXTRA_BIG_TEXT),
        ).joinToString("\n")
    }
}
