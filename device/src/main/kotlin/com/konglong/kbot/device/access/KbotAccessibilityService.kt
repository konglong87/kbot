package com.konglong.kbot.device.access

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import com.konglong.kbot.device.DeviceHub
import com.konglong.kbot.device.overlay.FloatingBar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 读屏、手势、截屏都靠这个服务。本身不处理事件，只是在连上时把自己交给 [DeviceHub]，
 * 并在运行中的 session 有变化时更新悬浮条。
 */
class KbotAccessibilityService : AccessibilityService() {
    private var scope: CoroutineScope? = null
    private var bar: FloatingBar? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        DeviceHub.service.value = this
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = s
        val b = FloatingBar(this) { id -> DeviceHub.stopSession(id) }
        bar = b
        s.launch { DeviceHub.statuses.collect { b.render(it) } }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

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
        if (DeviceHub.service.value === this) DeviceHub.service.value = null
        scope?.cancel()
        scope = null
        bar?.hide()
        bar = null
    }
}
