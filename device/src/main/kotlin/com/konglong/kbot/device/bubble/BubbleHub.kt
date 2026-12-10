package com.konglong.kbot.device.bubble

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

/** 悬浮球和 [com.konglong.kbot.device.DeviceModule] 之间的进程内中转：无障碍服务由系统创建，拿不到模块实例。 */
internal object BubbleHub {
    /** 由 :app 提供的桥；为 null 时不显示悬浮球。 */
    val bridge = MutableStateFlow<BubbleBridge?>(null)

    /** 悬浮球此刻是否显示在屏幕上；显示时悬浮进度条让位给它。 */
    val visible = MutableStateFlow(false)

    /** 悬浮球显示时由它登记：在主屏点 (x, y) 之前先让悬浮窗让开。 */
    @Volatile
    internal var yielder: ((Int, Int) -> Unit)? = null

    /**
     * 主屏动作执行器在发手势、点 (x, y) 之前调用：这一点被面板或球盖着就先收起面板 / 让触摸穿过去。
     * 在主线程执行完才返回；悬浮球没显示时什么都不做。
     */
    suspend fun yieldFor(x: Int, y: Int) {
        if (yielder == null) return
        withContext(Dispatchers.Main.immediate) { yielder?.invoke(x, y) }
    }
}
