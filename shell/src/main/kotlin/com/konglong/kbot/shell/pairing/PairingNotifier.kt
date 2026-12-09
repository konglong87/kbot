package com.konglong.kbot.shell.pairing

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import com.konglong.kbot.shell.ShellModule
import com.konglong.kbot.shell.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 配对通知：用户得留在系统「配对码」弹窗里（一切走就消失），所以配对码从通知栏的输入框填，
 * 不用切回应用。
 */
internal class PairingNotifier(private val context: Context) {
    private val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun canPost(): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun ensureChannel() {
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.shell_notif_channel), NotificationManager.IMPORTANCE_HIGH),
            )
        }
    }

    /** [canInput] 为 true 时带输入框，否则提示先打开配对弹窗。 */
    fun showWaiting(canInput: Boolean) {
        if (!canPost()) return
        ensureChannel()
        val b = base().setContentText(context.getString(if (canInput) R.string.shell_notif_input else R.string.shell_notif_waiting))
        if (canInput) {
            val remote = androidx.core.app.RemoteInput.Builder(KEY_CODE).setLabel(context.getString(R.string.shell_notif_input_label)).build()
            val intent = Intent(context, PairingInputReceiver::class.java).setComponent(ComponentName(context, PairingInputReceiver::class.java))
            // 回复要把输入写进 Intent，必须是可变的
            val pi = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            b.addAction(
                NotificationCompat.Action.Builder(0, context.getString(R.string.shell_notif_input_action), pi)
                    .addRemoteInput(remote).setAllowGeneratedReplies(false).build(),
            )
        }
        nm.notify(ID, b.build())
    }

    fun showWorking() = post(context.getString(R.string.shell_notif_working), ongoing = true)
    fun showSuccess() = post(context.getString(R.string.shell_notif_success), ongoing = false)
    fun showFailure(message: String) = post(context.getString(R.string.shell_notif_failed, message), ongoing = false)

    fun cancel() = nm.cancel(ID)

    private fun post(text: String, ongoing: Boolean) {
        if (!canPost()) return
        ensureChannel()
        nm.notify(ID, base().setContentText(text).setOngoing(ongoing).setTimeoutAfter(if (ongoing) 0 else 30_000).build())
    }

    private fun base() = NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_shell_notify)
        .setContentTitle(context.getString(R.string.shell_notif_title))
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setOnlyAlertOnce(true)
        .setAutoCancel(false)

    companion object {
        const val KEY_CODE = "code"
        private const val CHANNEL = "kbot_shell_pairing"
        private const val ID = 0x4b42
    }
}

/** 接收通知输入框里的配对码，转给 [PairingCoordinator]。 */
class PairingInputReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val code = androidx.core.app.RemoteInput.getResultsFromIntent(intent)?.getCharSequence(PairingNotifier.KEY_CODE)?.toString()?.trim()
        val coordinator = ShellModule.current?.pairing ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                coordinator.submit(code.orEmpty(), fromNotification = true)
            } finally {
                pending.finish()
            }
        }
    }
}
