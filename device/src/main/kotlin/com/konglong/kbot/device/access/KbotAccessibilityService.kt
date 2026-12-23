package com.konglong.kbot.device.access

import android.accessibilityservice.AccessibilityService
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import com.konglong.kbot.core.live.DarkTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.konglong.kbot.device.DeviceHub
import com.konglong.kbot.device.bubble.BubbleController
import com.konglong.kbot.device.bubble.BubbleHub
import com.konglong.kbot.device.overlay.FloatingBar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * 读屏、手势、截屏都靠这个服务。Live 启用期间只转发设置窗口变化序号，
 * 并在运行中的 session 有变化时更新悬浮条；常驻悬浮球也挂在这个服务上。
 */
class KbotAccessibilityService : AccessibilityService() {
    private var scope: CoroutineScope? = null
    private var bar: FloatingBar? = null
    private var bubble: BubbleController? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        DeviceHub.service.value = this
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = s
        val b = FloatingBar(this) { id -> DeviceHub.stopSession(id) }
        bar = b
        // 悬浮球显示时，进度并进球旁边的说明条里，悬浮进度条让位
        s.launch {
            combine(DeviceHub.statuses, BubbleHub.visible) { list, bubbleShown -> if (bubbleShown) emptyList() else list }
                .collect { b.render(it) }
        }
        bubble = BubbleController(this).also { it.start() }
    }

    private val revisions = MutableStateFlow(0L)
    internal val settingsChanges = revisions.asStateFlow()
    private var settingsObserved = false
    private var originalTypes: Int? = null
    private var screenContextObserved = false
    private val screenRevisions = MutableStateFlow(0L)
    internal val screenContextChanges = screenRevisions.asStateFlow()
    private val liveTypes = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
        AccessibilityEvent.TYPE_VIEW_SCROLLED or AccessibilityEvent.TYPE_VIEW_CLICKED or
        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
    /** 共享屏幕时另外订阅：窗口增减和新通知，用来判断画面上有没有盖着别的东西。 */
    private val shareTypes = liveTypes or AccessibilityEvent.TYPE_WINDOWS_CHANGED or
        AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED
    /** 共享期间最近一次收到通知的时刻（elapsedRealtime）。 */
    @Volatile internal var lastNotificationAt: Long? = null
        private set

    /** 只在 Live 开启期间增加订阅，结束时恢复系统原配置。 */
    internal fun observeSettings(active: Boolean) {
        if (active == (settingsObserved)) return
        settingsObserved = active
        syncObservedEvents()
    }

    internal fun observeScreenContext(active: Boolean) {
        if (screenContextObserved == active) return
        screenContextObserved = active
        syncObservedEvents()
    }

    private fun syncObservedEvents() {
        val info = serviceInfo ?: return
        val observing = settingsObserved || screenContextObserved
        if (observing && originalTypes == null) originalTypes = info.eventTypes
        val baseline = originalTypes ?: info.eventTypes
        val next = when {
            screenContextObserved -> baseline or shareTypes
            settingsObserved -> baseline or liveTypes
            else -> baseline
        }
        if (info.eventTypes != next) info.eventTypes = next
        serviceInfo = info
        if (!observing) originalTypes = null
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (originalTypes == null || event == null || event.eventType and shareTypes == 0) return
        val pkg = event.packageName?.toString()
        if (screenContextObserved) {
            if (event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) lastNotificationAt = SystemClock.elapsedRealtime()
            screenRevisions.value++
        }
        if (settingsObserved && pkg == DarkTheme.PACKAGE) revisions.value++
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        teardown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        teardown()
        super.onDestroy()
    }

    private fun teardown() {
        settingsObserved = false
        screenContextObserved = false
        originalTypes = null
        if (DeviceHub.service.value === this) DeviceHub.service.value = null
        screenRevisions.value++ // Invalidate pending cloud context even when no further accessibility event arrives.
        scope?.cancel()
        scope = null
        bubble?.dispose()
        bubble = null
        bar?.hide()
        bar = null
    }
}
