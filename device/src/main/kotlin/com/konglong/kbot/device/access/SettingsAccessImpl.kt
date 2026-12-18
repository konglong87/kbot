package com.konglong.kbot.device.access

import android.app.KeyguardManager
import android.graphics.Rect
import android.os.PowerManager
import android.view.accessibility.AccessibilityNodeInfo
import com.konglong.kbot.core.live.DarkTheme
import com.konglong.kbot.core.live.SettingsAccess
import com.konglong.kbot.core.screen.*
import com.konglong.kbot.device.DeviceHub
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** 真屏 Live 独立的、短生命周期的节点缓存，不覆盖 Agent 正在使用的 NodeStore。 */
internal class SettingsAccessImpl(private val service: KbotAccessibilityService) : SettingsAccess {
    override val changes = service.settingsChanges
    private val store = NodeStore()
    private val reader = AccessibilityScreenReader(service, store, DarkTheme.PACKAGE)
    private val keyguard = service.getSystemService(KeyguardManager::class.java)
    private val power = service.getSystemService(PowerManager::class.java)

    fun unlocked() = DeviceHub.service.value === service && !keyguard.isKeyguardLocked && power.isInteractive

    fun inSettings() = unlocked() && service.rootInActiveWindow?.packageName?.toString() == DarkTheme.PACKAGE

    fun stillAt(bounds: Bounds): Boolean {
        val held = store.get(0) ?: return false
        val expected = DarkTheme.node(held.snapshot) ?: return false
        val node = held.live[expected.id] ?: return false
        if (!node.refresh() || !node.isVisibleToUser || node.isChecked != expected.checked) return false
        val rect = Rect().also(node::getBoundsInScreen)
        return bounds == Bounds(rect.left, rect.top, rect.right, rect.bottom)
    }

    override suspend fun read(): ScreenSnapshot {
        check(inSettings())
        return reader.read(DisplayTarget.Main).also { check(inSettings() && it.packageName == DarkTheme.PACKAGE) }
    }

    /** 绝不回落到坐标点击。原生节点若已失效、换窗或状态已变，要求用户重新定位。 */
    override suspend fun click(snapshot: ScreenSnapshot, node: UiNode, beforeDispatch: () -> Unit): ActionOutcome {
        val held = store.get(0) ?: return ActionOutcome(false)
        if (held.snapshot !== snapshot || !inSettings()) return ActionOutcome(false)
        val live = held.live[node.id] ?: return ActionOutcome(false)
        if (!live.refresh() || !live.isVisibleToUser || !live.isEnabled || !live.isClickable || !live.isCheckable ||
            live.isChecked != node.checked || live.packageName?.toString() != DarkTheme.PACKAGE ||
            live.windowId != service.rootInActiveWindow?.windowId || live.viewIdResourceName != node.resourceId ||
            !DarkTheme.matches(live.text?.toString(), live.contentDescription?.toString())) return ActionOutcome(false)
        val rect = Rect().also(live::getBoundsInScreen)
        if (Bounds(rect.left, rect.top, rect.right, rect.bottom) != node.bounds || !unlocked()) return ActionOutcome(false)
        currentCoroutineContext().ensureActive()
        beforeDispatch()
        return ActionOutcome(live.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }
}
