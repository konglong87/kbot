package com.konglong.kbot.device.access

import android.view.Display
import android.app.ActivityOptions
import com.konglong.kbot.device.bubble.BubbleHub
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import com.konglong.kbot.core.screen.ActionOutcome
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.ScreenAction
import com.konglong.kbot.core.screen.ScreenActuator
import com.konglong.kbot.core.screen.ScrollDirection
import com.konglong.kbot.device.DeviceHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * 主屏的动作执行：点击、长按、滑动走 dispatchGesture；点节点优先对节点本身（或最近的可点击祖先）发 ACTION_CLICK；
 * 输入用 ACTION_SET_TEXT；滚动用 ACTION_SCROLL_*；返回和回桌面用全局动作；打开应用用启动 Intent。
 */
internal class AccessibilityActuator(
    private val context: Context,
    private val store: NodeStore,
) : ScreenActuator {

    private val mainHandler = Handler(Looper.getMainLooper())

    override suspend fun perform(target: DisplayTarget, action: ScreenAction): ActionOutcome {
        val service = DeviceHub.service.value
            ?: return ActionOutcome(false, "无障碍服务没开启，请先在系统设置里开启 kbot 的无障碍服务。")
        val displayId = target.displayId
        if (displayId != 0 && action !is ScreenAction.Tap && action !is ScreenAction.LongPress && action !is ScreenAction.Swipe) {
            return ActionOutcome(false, "主屏执行器不能操作虚拟屏 $displayId。")
        }
        // 落在 kbot 自己应用窗口上的手势一律不做
        val touchPoint = when (action) {
            is ScreenAction.Tap -> action.x to action.y
            is ScreenAction.LongPress -> action.x to action.y
            is ScreenAction.Swipe -> action.fromX to action.fromY
            else -> null
        }
        if (touchPoint != null) {
            val wins = service.windowsOnAllDisplays.get(displayId).orEmpty().map { it.facts() }
            if (SelfGuard.touchesOwnApp(wins, touchPoint.first, touchPoint.second, context.packageName)) {
                return ActionOutcome(false, SelfGuard.REFUSE_TOUCH)
            }
        }
        return try {
            when (action) {
                // 主屏上按坐标的手势，先让悬浮球和面板让开，免得点到自己的悬浮窗
                is ScreenAction.Tap -> {
                    if (displayId == 0) BubbleHub.yieldFor(action.x, action.y)
                    tap(service, displayId, action.x, action.y)
                }
                is ScreenAction.LongPress -> {
                    if (displayId == 0) BubbleHub.yieldFor(action.x, action.y)
                    gesture(service, displayId, point(action.x, action.y), action.durationMillis)
                }
                is ScreenAction.Swipe -> {
                    if (displayId == 0) BubbleHub.yieldFor(action.fromX, action.fromY)
                    gesture(service, displayId, line(action), action.durationMillis)
                }
                is ScreenAction.TapNode -> tapNode(service, displayId, action.nodeId)
                is ScreenAction.InputText -> withContext(Dispatchers.Default) { inputText(service, displayId, action) }
                is ScreenAction.Scroll -> scroll(service, displayId, action)
                ScreenAction.Back -> global(service, AccessibilityService.GLOBAL_ACTION_BACK, "返回")
                ScreenAction.Home -> global(service, AccessibilityService.GLOBAL_ACTION_HOME, "回桌面")
                is ScreenAction.LaunchApp -> launchApp(service, action.packageName)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ActionOutcome(false, "执行出错：${e.message ?: e::class.simpleName}")
        }
    }

    // ---- 手势 ----

    private fun point(x: Int, y: Int) = Path().apply { moveTo(x.toFloat(), y.toFloat()) }

    private fun line(s: ScreenAction.Swipe) = Path().apply {
        moveTo(s.fromX.toFloat(), s.fromY.toFloat())
        lineTo(s.toX.toFloat(), s.toY.toFloat())
    }

    private suspend fun tap(service: AccessibilityService, displayId: Int, x: Int, y: Int) =
        gesture(service, displayId, point(x, y), TAP_MILLIS)

    /** 发手势并等系统回调：完成 → 成功；被取消或被拒绝 → 失败。 */
    private suspend fun gesture(service: AccessibilityService, displayId: Int, path: Path, durationMillis: Long): ActionOutcome =
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                val desc = GestureDescription.Builder()
                    .setDisplayId(displayId)
                    .addStroke(GestureDescription.StrokeDescription(path, 0, durationMillis.coerceAtLeast(1)))
                    .build()
                val callback = object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(ActionOutcome(true))
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(ActionOutcome(false, "手势被系统取消（可能界面正好在切换，或被别的手势打断）。"))
                    }
                }
                if (!service.dispatchGesture(desc, callback, mainHandler) && cont.isActive) {
                    cont.resume(ActionOutcome(false, "系统拒绝了这次手势。"))
                }
            }
        }

    // ---- 节点操作 ----

    private suspend fun tapNode(service: AccessibilityService, displayId: Int, nodeId: Int): ActionOutcome {
        val held = store.get(displayId) ?: return ActionOutcome(false, "还没读过屏，请先读屏。")
        val ui = held.snapshot.nodes.firstOrNull { it.id == nodeId }
        val node = held.live[nodeId]
        if (ui == null || node == null) return ActionOutcome(false, "node_id $nodeId 不存在或已过期，请重新读屏。")
        if (node.packageName?.toString() == context.packageName) return ActionOutcome(false, SelfGuard.REFUSE_TOUCH)

        if (withContext(Dispatchers.Default) { clickNodeOrAncestor(node) }) return ActionOutcome(true)
        // 节点点不了（或已经失效）：点它可见部分的中心
        return tap(service, displayId, ui.bounds.centerX, ui.bounds.centerY)
    }

    private fun clickNodeOrAncestor(start: AccessibilityNodeInfo): Boolean {
        if (!start.refresh()) return false
        var cur: AccessibilityNodeInfo? = start
        var depth = 0
        while (cur != null && depth <= MAX_ANCESTORS) {
            if (cur.isClickable && cur.isEnabled && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            cur = cur.parent
            depth++
        }
        return false
    }

    private fun inputText(service: KbotAccessibilityService, displayId: Int, a: ScreenAction.InputText): ActionOutcome {
        val held = store.get(displayId)
        val node: AccessibilityNodeInfo = if (a.nodeId != null) {
            held?.live?.get(a.nodeId) ?: return ActionOutcome(false, "node_id ${a.nodeId} 不存在或已过期，请重新读屏。")
        } else {
            focusedInput(service, displayId) ?: return ActionOutcome(false, "当前没有获得焦点的输入框，请先点一下输入框。")
        }
        if (!node.refresh()) return ActionOutcome(false, "输入框已经不在界面上了，请重新读屏。")
        if (node.packageName?.toString() == context.packageName) return ActionOutcome(false, SelfGuard.REFUSE_TOUCH)
        if (!node.isEditable) return ActionOutcome(false, "这个控件不是输入框。")

        val old = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        val finalText = if (a.replace) a.text else old + a.text
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, finalText) }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return ActionOutcome(true)
        return if (pasteInstead(node, a, old)) ActionOutcome(true) else ActionOutcome(false, "这个输入框不接受直接输入文字。")
    }

    /** SET_TEXT 不被支持时退而求其次：把文字放进剪贴板再粘贴。 */
    private fun pasteInstead(node: AccessibilityNodeInfo, a: ScreenAction.InputText, old: String): Boolean {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("kbot", a.text))
        val sel = Bundle().apply {
            val start = if (a.replace) 0 else old.length
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, old.length)
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
        return node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    private fun focusedInput(service: KbotAccessibilityService, displayId: Int): AccessibilityNodeInfo? {
        for (w in service.windowsOnAllDisplays.get(displayId).orEmpty()) {
            w.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { return it }
        }
        return null
    }

    private suspend fun scroll(service: AccessibilityService, displayId: Int, a: ScreenAction.Scroll): ActionOutcome {
        val held = store.get(displayId) ?: return ActionOutcome(false, "还没读过屏，请先读屏。")
        val ui = if (a.nodeId != null) {
            held.snapshot.nodes.firstOrNull { it.id == a.nodeId }
                ?: return ActionOutcome(false, "node_id ${a.nodeId} 不存在或已过期，请重新读屏。")
        } else {
            held.snapshot.nodes.filter { it.scrollable }.maxByOrNull { it.bounds.width.toLong() * it.bounds.height }
        }
        val actionId = when (a.direction) {
            ScrollDirection.UP -> AccessibilityAction.ACTION_SCROLL_UP.id
            ScrollDirection.DOWN -> AccessibilityAction.ACTION_SCROLL_DOWN.id
            ScrollDirection.LEFT -> AccessibilityAction.ACTION_SCROLL_LEFT.id
            ScrollDirection.RIGHT -> AccessibilityAction.ACTION_SCROLL_RIGHT.id
        }
        val live = ui?.let { held.live[it.id] }
        if (live != null && withContext(Dispatchers.Default) { scrollNode(live, actionId) }) return ActionOutcome(true)

        // 节点不支持滚动动作：在区域里滑一下。往下看内容 = 手指往上划
        val left = ui?.bounds?.left ?: 0
        val top = ui?.bounds?.top ?: 0
        val w = ui?.bounds?.width ?: held.snapshot.width
        val h = ui?.bounds?.height ?: held.snapshot.height
        val swipe = when (a.direction) {
            ScrollDirection.DOWN -> ScreenAction.Swipe(left + w / 2, top + h * 3 / 4, left + w / 2, top + h / 4, 350)
            ScrollDirection.UP -> ScreenAction.Swipe(left + w / 2, top + h / 4, left + w / 2, top + h * 3 / 4, 350)
            ScrollDirection.RIGHT -> ScreenAction.Swipe(left + w * 3 / 4, top + h / 2, left + w / 4, top + h / 2, 350)
            ScrollDirection.LEFT -> ScreenAction.Swipe(left + w / 4, top + h / 2, left + w * 3 / 4, top + h / 2, 350)
        }
        return gesture(service, displayId, line(swipe), swipe.durationMillis)
    }

    private fun scrollNode(start: AccessibilityNodeInfo, actionId: Int): Boolean {
        if (!start.refresh()) return false
        var cur: AccessibilityNodeInfo? = start
        var depth = 0
        while (cur != null && depth <= MAX_ANCESTORS) {
            if (cur.actionList.any { it.id == actionId } && cur.performAction(actionId)) return true
            cur = cur.parent
            depth++
        }
        return false
    }

    // ---- 全局动作和启动应用 ----

    private suspend fun global(service: AccessibilityService, action: Int, name: String): ActionOutcome =
        withContext(Dispatchers.Main) {
            if (service.performGlobalAction(action)) ActionOutcome(true) else ActionOutcome(false, "系统没有执行「$name」。")
        }

    @Suppress("DEPRECATION")
    private suspend fun launchApp(service: AccessibilityService, nameOrPackage: String): ActionOutcome =
        withContext(Dispatchers.Main) {
            val pm = context.packageManager
            var intent = pm.getLaunchIntentForPackage(nameOrPackage)
            if (intent == null) {
                // 不是包名就当应用名称，在桌面能看到的应用里找
                val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val apps = pm.queryIntentActivities(launcher, 0)
                val hit = apps.firstOrNull { it.loadLabel(pm).toString().equals(nameOrPackage, ignoreCase = true) }
                    ?: apps.firstOrNull { it.loadLabel(pm).toString().contains(nameOrPackage, ignoreCase = true) }
                intent = hit?.activityInfo?.packageName?.let { pm.getLaunchIntentForPackage(it) }
            }
            if (intent == null) return@withContext ActionOutcome(false, "没找到叫「$nameOrPackage」的应用，或它没有桌面图标。")
            val target = intent.component?.packageName ?: intent.`package`
            if (target == context.packageName) return@withContext ActionOutcome(false, SelfGuard.REFUSE_LAUNCH)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            // 明确在主屏启动：这个应用的任务如果还留在某块后台虚拟屏上，不指定的话系统会把它调到那块屏的前台，
            // 主屏上什么都看不到。
            val options = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY)
            service.startActivity(intent, options.toBundle())
            ActionOutcome(true)
        }

    private companion object {
        const val TAP_MILLIS = 50L
        const val MAX_ANCESTORS = 6
    }
}
