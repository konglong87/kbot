package com.konglong.kbot.device.access

import android.content.Context
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.util.DisplayMetrics
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.konglong.kbot.core.screen.Bounds
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.ScreenReader
import com.konglong.kbot.core.screen.ScreenSnapshot
import com.konglong.kbot.core.screen.UiNode
import com.konglong.kbot.core.screen.compress.ScreenCompressor
import com.konglong.kbot.device.DeviceHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 用无障碍服务读屏：按 displayId 取那块屏上的窗口，转成 [UiNode]（只要屏幕内可见的），再压缩成文字。
 * 主屏和虚拟屏走同一条路。每次读完把 id → 真实节点的映射存进 [NodeStore]。
 */
internal class AccessibilityScreenReader(
    private val context: Context,
    private val store: NodeStore,
    private val requiredPackage: String? = null,
) : ScreenReader {

    override suspend fun read(target: DisplayTarget): ScreenSnapshot = withContext(Dispatchers.Default) {
        val service = DeviceHub.service.value
            ?: throw IllegalStateException("无障碍服务没开启，请先在系统设置里开启 kbot 的无障碍服务。")
        val displayId = target.displayId
        // 界面切换的瞬间窗口可能暂时取不到，稍等再试
        // 冷启动的应用先显示启动画面，没有可读的节点，最多等 3 秒左右
        for (attempt in 1..READ_ATTEMPTS) {
            readOnce(service, target, displayId)?.let { return@withContext it }
            if (attempt < READ_ATTEMPTS) delay(300)
        }
        throw IllegalStateException(
            if (displayId == 0) "读不到屏幕内容（窗口为空或应用不允许读取）。"
            else "读不到虚拟屏 $displayId 上的窗口：屏幕还没有内容，或无障碍服务看不到这块屏。",
        )
    }

    @Suppress("DEPRECATION")
    private fun readOnce(service: KbotAccessibilityService, target: DisplayTarget, displayId: Int): ScreenSnapshot? {
        val display = (context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).getDisplay(displayId)
            ?: throw IllegalStateException("屏幕 $displayId 不存在。")
        val metrics = DisplayMetrics().also { display.getRealMetrics(it) }
        val screen = Rect(0, 0, metrics.widthPixels, metrics.heightPixels)

        val windows = service.windowsOnAllDisplays.get(displayId).orEmpty()
        val chosen = chooseWindows(windows, screen)
        if (chosen.windows.isEmpty()) return null
        // kbot 自己的界面不交给模型：既看不到内容，也就没有可以点的编号
        if (SelfGuard.ownAppShown(chosen.windows.map { it.facts() }, context.packageName)) {
            val self = SelfGuard.selfSnapshot(target, context.packageName, screen.width(), screen.height(), System.currentTimeMillis())
            store.put(displayId, NodeStore.Held(self, emptyMap()))
            return self
        }

        val ui = ArrayList<UiNode>()
        val live = HashMap<Int, AccessibilityNodeInfo>()
        var pkg: String? = null
        for (w in chosen.windows) {
            val root = w.root ?: continue
            if (requiredPackage != null && root.packageName?.toString() != requiredPackage) continue
            if (pkg == null && w.type == AccessibilityWindowInfo.TYPE_APPLICATION) pkg = root.packageName?.toString()
            walk(root, null, 0, screen, ui, live)
        }
        if (ui.isEmpty()) return null
        if (pkg == null) pkg = chosen.windows.firstNotNullOfOrNull { it.root?.packageName?.toString() }

        val compressed = ScreenCompressor.compress(pkg, screen.width(), screen.height(), ui)
        val text = if (chosen.keyboardShown) compressed.text + "\n（输入法键盘已弹出，会遮住屏幕下方）" else compressed.text
        val snapshot = ScreenSnapshot(target, pkg, screen.width(), screen.height(), ui, text, System.currentTimeMillis())
        store.put(displayId, NodeStore.Held(snapshot, live))
        return snapshot
    }

    private class Chosen(val windows: List<AccessibilityWindowInfo>, val keyboardShown: Boolean)

    /**
     * 从上到下挑窗口：去掉输入法、各种悬浮层（包括我们自己的悬浮条）、状态栏/导航栏这类细条；
     * 一直挑到第一个几乎铺满屏幕的应用窗口为止（它下面的窗口被盖住了，不用看）。
     */
    private fun chooseWindows(all: List<AccessibilityWindowInfo>, screen: Rect): Chosen {
        var keyboard = false
        val out = ArrayList<AccessibilityWindowInfo>()
        val screenArea = screen.width().toLong() * screen.height()
        for (w in all.sortedByDescending { it.layer }) {
            when (w.type) {
                AccessibilityWindowInfo.TYPE_INPUT_METHOD -> { keyboard = true; continue }
                AccessibilityWindowInfo.TYPE_APPLICATION, AccessibilityWindowInfo.TYPE_SYSTEM -> {}
                else -> continue
            }
            val b = Rect().also { w.getBoundsInScreen(it) }
            val root = w.root ?: continue
            val pkg = root.packageName?.toString()
            if (w.type == AccessibilityWindowInfo.TYPE_SYSTEM && pkg == "com.android.systemui" && b.height() < screen.height() / 4) continue
            out += w
            val covers = b.width().toLong() * b.height() >= screenArea * 85 / 100
            if (w.type == AccessibilityWindowInfo.TYPE_APPLICATION && covers) break
        }
        return Chosen(out, keyboard)
    }

    private fun walk(
        node: AccessibilityNodeInfo,
        parentId: Int?,
        depth: Int,
        screen: Rect,
        out: MutableList<UiNode>,
        live: MutableMap<Int, AccessibilityNodeInfo>,
    ) {
        if (out.size >= MAX_NODES || depth > MAX_DEPTH) return
        if (!node.isVisibleToUser) return
        val r = Rect().also { node.getBoundsInScreen(it) }
        if (!r.intersect(screen)) return

        val id = out.size
        val showingHint = node.isShowingHintText
        var cls = node.className?.toString().orEmpty()
        if (node.isPassword) cls += "\$Password"
        out += UiNode(
            id = id,
            parentId = parentId,
            className = cls,
            text = if (showingHint) null else node.text?.toString(),
            contentDescription = node.contentDescription?.toString(),
            hint = node.hintText?.toString(),
            resourceId = node.viewIdResourceName,
            bounds = Bounds(r.left, r.top, r.right, r.bottom),
            clickable = node.isClickable,
            longClickable = node.isLongClickable,
            editable = node.isEditable,
            scrollable = node.isScrollable,
            checkable = node.isCheckable,
            checked = node.isChecked,
            enabled = node.isEnabled,
            focused = node.isFocused,
            selected = node.isSelected,
        )
        live[id] = node
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            walk(c, id, depth + 1, screen, out, live)
        }
    }

    private companion object {
        const val MAX_NODES = 2500
        const val MAX_DEPTH = 80
        const val READ_ATTEMPTS = 10
    }

}

internal fun android.view.accessibility.AccessibilityWindowInfo.facts(): SelfGuard.Win {
    val b = Rect().also { getBoundsInScreen(it) }
    return SelfGuard.Win(
        isApplication = type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION,
        layer = layer,
        left = b.left, top = b.top, right = b.right, bottom = b.bottom,
        pkg = root?.packageName?.toString(),
    )
}
