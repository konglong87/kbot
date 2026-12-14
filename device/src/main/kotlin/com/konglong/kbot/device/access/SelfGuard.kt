package com.konglong.kbot.device.access

import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.ScreenSnapshot

/**
 * 不让 bot 看到或操作 kbot 自己的界面：kbot 的设置（服务地址、密钥）和别的对话里的「同意」
 * 只能由用户亲手操作，不能被屏幕上的内容诱导着改。
 */
internal object SelfGuard {
    /** 一个窗口里判断用得到的几样东西，和系统类型解耦，方便单测。 */
    data class Win(val isApplication: Boolean, val layer: Int, val left: Int, val top: Int, val right: Int, val bottom: Int, val pkg: String?) {
        fun contains(x: Int, y: Int) = x >= left && x < right && y >= top && y < bottom
    }

    const val SELF_TEXT = "当前屏幕是 kbot 自己的界面：看不到内容，也不能在这里操作。需要的话先回桌面或打开别的应用。"
    const val REFUSE_TOUCH = "这一下会落在 kbot 自己的界面上，不能操作。kbot 的设置和其他对话只能由用户亲手操作。"
    const val REFUSE_LAUNCH = "不能打开 kbot 自己。kbot 的设置和其他对话只能由用户亲手操作。"

    /** 读屏挑出来的窗口里有 kbot 自己的应用窗口：这一屏不交给模型。 */
    fun ownAppShown(windows: List<Win>, own: String): Boolean = windows.any { it.isApplication && it.pkg == own }

    /** 坐标 (x, y) 落在哪个应用窗口上（最上层的那个）；悬浮层不算，悬浮球有自己的让位逻辑。 */
    fun appWindowAt(windows: List<Win>, x: Int, y: Int): Win? =
        windows.filter { it.isApplication && it.contains(x, y) }.maxByOrNull { it.layer }

    fun touchesOwnApp(windows: List<Win>, x: Int, y: Int, own: String): Boolean = appWindowAt(windows, x, y)?.pkg == own

    fun selfSnapshot(target: DisplayTarget, own: String, width: Int, height: Int, now: Long) =
        ScreenSnapshot(target, own, width, height, emptyList(), SELF_TEXT, now)
}
