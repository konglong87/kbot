package com.konglong.kbot.device

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import com.konglong.kbot.core.event.EventBus
import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.ScreenActuator
import com.konglong.kbot.core.screen.ScreenCapturer
import com.konglong.kbot.core.screen.ScreenReader
import com.konglong.kbot.core.screen.ScreenWatch
import com.konglong.kbot.core.screen.SensitivityClassifier
import com.konglong.kbot.core.tools.phone.DefaultSensitivityClassifier
import com.konglong.kbot.device.access.AccessibilityActuator
import com.konglong.kbot.device.access.AccessibilityCapturer
import com.konglong.kbot.device.access.AccessibilityScreenReader
import com.konglong.kbot.device.access.FrameGuard
import com.konglong.kbot.device.access.NodeStore
import com.konglong.kbot.device.access.displayId
import com.konglong.kbot.device.bubble.BubbleBridge
import com.konglong.kbot.device.bubble.BubbleHub
import com.konglong.kbot.device.bubble.BubbleSettings
import com.konglong.kbot.device.overlay.ConfirmCard
import com.konglong.kbot.device.overlay.SessionStatusTracker
import com.konglong.kbot.device.service.RunningSessionsService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * :device 对外的入口，由 :app 的 AppContainer 构造。
 * 无障碍读屏、手势、系统截屏、悬浮进度条、前台服务都在这里汇总。
 */
class DeviceModule(
    context: Context,
    private val scope: CoroutineScope,
    private val events: EventBus,
    /** 悬浮条上点「停止」时调用。 */
    private val stopSession: (sessionId: String) -> Unit,
) {
    private val appContext = context.applicationContext
    private val store = NodeStore()

    /** 无障碍服务是否已开启并连上。 */
    val accessibilityEnabled: StateFlow<Boolean> =
        DeviceHub.service.map { it != null }.stateIn(scope, SharingStarted.Eagerly, DeviceHub.service.value != null)

    /** 主屏和虚拟屏的读屏（无障碍，按 displayId 取窗口）。 */
    val screenReader: ScreenReader = AccessibilityScreenReader(appContext, store)

    /** 主屏的动作执行（无障碍手势 + 启动 App）。 */
    val mainActuator: ScreenActuator = AccessibilityActuator(appContext, store)

    /** 主屏截屏（无障碍 takeScreenshot，API 30+）。 */
    val mainCapturer: ScreenCapturer = AccessibilityCapturer()

    /** 某块屏的界面变化信号，动作做完后用它判断界面稳定没有；收不到时返回 null。 */
    fun watchScreen(target: DisplayTarget): ScreenWatch? {
        val service = DeviceHub.service.value ?: return null
        val id = target.displayId
        val flow = service.changesOf(id) ?: return null
        return object : ScreenWatch {
            override val changes = flow
            override fun foreground(): String? = service.windowsOnAllDisplays.get(id).orEmpty()
                .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.maxByOrNull { it.layer }?.root?.packageName?.toString()
        }
    }

    val sensitivityClassifier: SensitivityClassifier = DefaultSensitivityClassifier()

    val screenContextChanges get() = DeviceHub.service.value?.screenContextChanges
    fun screenLocked(): Boolean = appContext.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    /** Cloud sharing needs one focused application, not a merged tree from a modal and its background. */
    fun canShareWindow(pkg: String?): Boolean {
        if (pkg.isNullOrBlank() || pkg == appContext.packageName || pkg in BLOCKED_SURFACES || screenLocked()) return false
        val windows = DeviceHub.service.value?.windows ?: return false
        val focused = windows.singleOrNull { it.isFocused } ?: return false
        if (focused.type != AccessibilityWindowInfo.TYPE_APPLICATION || focused.root?.packageName?.toString() != pkg) return false
        return windows.none { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.id != focused.id }
    }

    /** 整屏画面能不能发：除了应用本身，屏幕上不能盖着通知、输入法或别的悬浮内容。 */
    fun canShareFrame(pkg: String?): Boolean {
        val service = DeviceHub.service.value ?: return false
        if (!canShareWindow(pkg) || !FrameGuard.quiet(service.lastNotificationAt, SystemClock.elapsedRealtime())) return false
        val metrics = service.getSystemService(WindowManager::class.java).maximumWindowMetrics
        val bars = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val density = service.resources.displayMetrics.density
        val slack = (BAR_SLACK_DP * density).toInt()
        val area = Rect()
        return FrameGuard.clear(
            service.windows.map { w ->
                w.getBoundsInScreen(area)
                FrameGuard.Win(w.frameKind(), area.left, area.top, area.right, area.bottom)
            },
            metrics.bounds.width(), metrics.bounds.height(),
            FrameGuard.Bars(bars.left + slack, bars.top + slack, bars.right + slack, bars.bottom + slack),
            (BALL_LIMIT_DP * density).toInt(),
        )
    }

    private fun AccessibilityWindowInfo.frameKind() = when (type) {
        AccessibilityWindowInfo.TYPE_APPLICATION -> FrameGuard.Kind.APPLICATION
        AccessibilityWindowInfo.TYPE_INPUT_METHOD -> FrameGuard.Kind.KEYBOARD
        AccessibilityWindowInfo.TYPE_SYSTEM -> FrameGuard.Kind.SYSTEM
        AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> FrameGuard.Kind.OVERLAY
        else -> FrameGuard.Kind.OTHER
    }

    /**
     * 在当前应用上面弹一张确认卡片，用户不用切回 kbot，要操作的页面就不会变。要在主线程调用。
     * 无障碍服务没连上或屏幕锁着时返回 null。[decide] 最多回调一次。
     */
    fun showConfirmCard(summary: String, decide: (Boolean) -> Unit): AutoCloseable? {
        val service = DeviceHub.service.value ?: return null
        if (screenLocked()) return null
        return ConfirmCard(service, summary, decide)
    }

    /** A separate NodeStore prevents passive screen observation from invalidating action-tool node IDs. */
    fun createScreenContextReader(): ScreenReader = AccessibilityScreenReader(appContext, NodeStore())
    fun observeScreenContext(active: Boolean) { DeviceHub.service.value?.observeScreenContext(active) }

    /** 常驻悬浮球用的桥，由 AppContainer 在启动时赋值；为 null 时不显示悬浮球。 */
    var bubbleBridge: BubbleBridge? = null
        set(value) {
            field = value
            BubbleHub.bridge.value = value
        }

    private val bubbleSettings = BubbleSettings.get(appContext)

    /** 常驻悬浮球的开关（存在 :device 自己的 SharedPreferences 里）。 */
    val bubbleEnabled: StateFlow<Boolean> = bubbleSettings.enabled

    fun setBubbleEnabled(enabled: Boolean) = bubbleSettings.setEnabled(enabled)

    /**
     * 悬浮条上显示的名字（一般是 bot 名）。session 第一次出现时调用一次，查不到返回 null。
     * 由 :app 设置；不设置时悬浮条只显示「任务」。
     */
    @Volatile
    var sessionLabel: suspend (sessionId: String) -> String? = { null }

    private val tracker: SessionStatusTracker = SessionStatusTracker { id ->
        scope.launch { sessionLabel(id)?.let { tracker.setLabel(id, it) } }
    }

    private var started = false

    /** 应用启动时调用一次：开始监听事件，按需显示悬浮进度条、启停前台服务。 */
    fun start() {
        if (started) return
        started = true
        DeviceHub.stopSession = stopSession
        scope.launch {
            events.events.collect {
                tracker.onEvent(it)
                // 从通知上点同意时通知栏还开着，盖住了要操作的应用，批准后的复核过不了
                if (it is KbotEvent.ConfirmationResolved && it.approved && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    DeviceHub.service.value?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
                }
            }
        }
        scope.launch {
            var wasRunning = false
            tracker.statuses.collect { list ->
                DeviceHub.statuses.value = list
                val running = list.isNotEmpty()
                // 空 → 有任务时拉起前台服务；有任务 → 空时服务自己会关
                if (running && !wasRunning) RunningSessionsService.start(appContext)
                wasRunning = running
            }
        }
    }
}

private const val BAR_SLACK_DP = 6
private const val BALL_LIMIT_DP = 72
private val BLOCKED_SURFACES = setOf("android", "com.android.systemui", "com.android.permissioncontroller",
    "com.google.android.permissioncontroller", "com.android.packageinstaller", "com.google.android.packageinstaller")
