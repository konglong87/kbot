package com.konglong.kbot.device

import com.konglong.kbot.device.access.KbotAccessibilityService
import com.konglong.kbot.device.overlay.SessionStatus
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * 进程内的小中转站：无障碍服务和前台服务由系统创建，拿不到 DeviceModule，
 * 所以通过它拿到当前连上的服务、运行中的 session 列表和停止回调。
 */
internal object DeviceHub {
    /** 当前连上的无障碍服务，没开启或被系统断开时为 null。 */
    val service = MutableStateFlow<KbotAccessibilityService?>(null)

    /** 正在运行的 session，悬浮条和前台服务据此显示。 */
    val statuses = MutableStateFlow<List<SessionStatus>>(emptyList())

    @Volatile
    var stopSession: (String) -> Unit = {}
}
