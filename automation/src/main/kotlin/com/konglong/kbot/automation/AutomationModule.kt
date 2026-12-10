package com.konglong.kbot.automation

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.konglong.kbot.core.automation.AlarmBackedScheduler
import com.konglong.kbot.core.automation.AutomationEngine
import com.konglong.kbot.core.automation.AutomationRepository
import com.konglong.kbot.core.automation.AutomationScheduler
import com.konglong.kbot.core.automation.ProactiveNotifier
import com.konglong.kbot.core.event.EventBus
import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.repo.BotRepository
import com.konglong.kbot.core.repo.SessionRepository
import com.konglong.kbot.core.session.SessionRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/** 自动任务需要用户授权的几样东西，界面拿它提示和引导。 */
data class AutomationPermissions(
    /** 精确闹钟。没有时到点会晚几分钟。 */
    val exactAlarm: Boolean,
    /** 通知使用权。只有「收到通知时」这类任务需要。 */
    val notificationListener: Boolean,
    /** 发通知的权限。没有时跑完了也不会来找你。 */
    val postNotifications: Boolean,
)

/** 可以挑来当通知来源的应用。 */
data class InstalledApp(val packageName: String, val label: String)

/**
 * :automation 对外的入口，由 :app 的 AppContainer 构造。
 * 按时间（系统闹钟）、通知（通知监听）、任务进度（事件总线）触发自动任务；任何 session 在 kbot 不在前台时跑完、失败或要确认，主动发通知。
 */
class AutomationModule(
    context: Context,
    private val scope: CoroutineScope,
    private val automations: AutomationRepository,
    private val bots: BotRepository,
    private val sessions: SessionRepository,
    private val events: EventBus,
    /** 运行时是懒加载的，用的时候再取。 */
    private val runtime: () -> SessionRuntime,
) {
    private val appContext = context.applicationContext
    private val alarms = AndroidAlarmPort(appContext)

    val scheduler: AutomationScheduler = AlarmBackedScheduler(automations, alarms)

    private val engine = AutomationEngine(
        automations = automations,
        bots = bots,
        sessions = sessions,
        scheduler = scheduler,
        runtime = runtime,
        ownPackage = appContext.packageName,
    )
    private val foreground = ForegroundTracker()
    private val sink = SystemNoticeSink(appContext)
    private val notifier = ProactiveNotifier(events, sessions, bots, sink, isForeground = { foreground.isForeground })
    private val started = AtomicBoolean(false)

    /** 应用启动时调用一次：恢复排期、开始监听任务进度。 */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        AutomationHost.current = AutomationHost(scope, engine, runtime)
        (appContext as? Application)?.registerActivityLifecycleCallbacks(foreground)
        sink.ensureChannels()
        scope.launch { engine.restore() }
        scope.launch {
            events.events.collect { e ->
                if (e is KbotEvent.StateChanged) scope.launch { engine.onStateChanged(e) }
            }
        }
        notifier.start(scope)
    }

    /** 立刻跑一次这个任务（不改排期）。 */
    suspend fun runNow(automationId: String): Boolean = engine.runNow(automationId)

    fun permissions(): AutomationPermissions = AutomationPermissions(
        exactAlarm = alarms.canScheduleExact,
        notificationListener = isListenerEnabled(),
        postNotifications = if (Build.VERSION.SDK_INT >= 33) {
            appContext.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            appContext.getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled()
        },
    )

    /** 跳到「允许精确闹钟」的系统页；系统版本太低不需要这个权限时返回 null。 */
    fun exactAlarmSettingsIntent(): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${appContext.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            null
        }

    fun notificationListenerSettingsIntent(): Intent =
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun notificationSettingsIntent(): Intent =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, appContext.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** 桌面上有图标的应用，给「收到哪个应用的通知」做选择。 */
    fun launcherApps(): List<InstalledApp> {
        val pm = appContext.packageManager
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(query, 0)
            .map { InstalledApp(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
            .filter { it.packageName != appContext.packageName }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    /** 包名对应的应用名，查不到就原样返回包名。 */
    fun appLabel(packageName: String): String = try {
        val pm = appContext.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        packageName
    }

    private fun isListenerEnabled(): Boolean {
        val enabled = Settings.Secure.getString(appContext.contentResolver, "enabled_notification_listeners").orEmpty()
        return enabled.split(':').any { it.startsWith("${appContext.packageName}/") }
    }

    companion object {
        /** 点通知跳转时带的 extra：要打开的 session id。MainActivity 读到它就进对应的聊天页。 */
        const val EXTRA_SESSION_ID = "com.konglong.kbot.extra.SESSION_ID"
    }
}
