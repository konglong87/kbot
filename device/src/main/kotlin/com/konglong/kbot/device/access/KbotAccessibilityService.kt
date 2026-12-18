package com.konglong.kbot.device.access

import android.accessibilityservice.AccessibilityService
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
    private var originalTypes: Int? = null
    private val liveTypes = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
        AccessibilityEvent.TYPE_VIEW_SCROLLED or AccessibilityEvent.TYPE_VIEW_CLICKED or
        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED

    /** 只在 Live 开启期间增加订阅，结束时恢复系统原配置。 */
    internal fun observeSettings(active: Boolean) {
        if (active == (originalTypes != null)) return
        val info = serviceInfo ?: return
        if (active) {
            originalTypes = info.eventTypes
            info.eventTypes = info.eventTypes or liveTypes
        } else {
            info.eventTypes = checkNotNull(originalTypes)
            originalTypes = null
        }
        serviceInfo = info
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (originalTypes == null || event == null || event.eventType and liveTypes == 0) return
        if (event.packageName?.toString() == DarkTheme.PACKAGE) revisions.value++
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
        originalTypes = null
        if (DeviceHub.service.value === this) DeviceHub.service.value = null
        scope?.cancel()
        scope = null
        bubble?.dispose()
        bubble = null
        bar?.hide()
        bar = null
    }
}
