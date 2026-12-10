package com.konglong.kbot.device.bubble

import kotlinx.coroutines.flow.MutableStateFlow

/** 悬浮球和 [com.konglong.kbot.device.DeviceModule] 之间的进程内中转：无障碍服务由系统创建，拿不到模块实例。 */
internal object BubbleHub {
    /** 由 :app 提供的桥；为 null 时不显示悬浮球。 */
    val bridge = MutableStateFlow<BubbleBridge?>(null)

    /** 悬浮球此刻是否显示在屏幕上；显示时悬浮进度条让位给它。 */
    val visible = MutableStateFlow(false)
}
