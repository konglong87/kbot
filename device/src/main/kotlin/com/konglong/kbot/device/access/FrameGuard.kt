package com.konglong.kbot.device.access

/**
 * 截屏截的是整个屏幕，读屏却只看应用窗口。画面要发到云端之前，先确认应用上面没有别的东西：
 * 顶部弹出的通知、输入法、别的应用的悬浮窗、kbot 自己的进度条和面板，都可能带着用户没打算共享的内容。
 */
internal object FrameGuard {
    enum class Kind { APPLICATION, KEYBOARD, SYSTEM, OVERLAY, OTHER }

    data class Win(val kind: Kind, val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = right - left
        val height get() = bottom - top
    }

    /** 四条边上允许出现的系统栏有多厚，像素。 */
    data class Bars(val left: Int, val top: Int, val right: Int, val bottom: Int)

    /** 收到通知后，横幅会在屏幕上停几秒；有些系统不把它报成窗口，所以这段时间里一律不截。 */
    const val NOTIFICATION_QUIET_MS = 10_000L

    fun quiet(lastNotificationAt: Long?, now: Long) = lastNotificationAt == null || now - lastNotificationAt >= NOTIFICATION_QUIET_MS

    /** [ballPx]：常驻悬浮球这么大的悬浮层不带内容，可以放过；更大的一律不行。 */
    fun clear(windows: List<Win>, width: Int, height: Int, bars: Bars, ballPx: Int): Boolean = windows.all { w ->
        if (w.width <= 0 || w.height <= 0) return@all true
        when (w.kind) {
            Kind.APPLICATION -> true
            Kind.KEYBOARD, Kind.OTHER -> false
            Kind.OVERLAY -> w.width <= ballPx && w.height <= ballPx
            Kind.SYSTEM -> (w.top <= 0 && w.height <= bars.top) || (w.bottom >= height && w.height <= bars.bottom) ||
                (w.left <= 0 && w.width <= bars.left) || (w.right >= width && w.width <= bars.right)
        }
    }
}
