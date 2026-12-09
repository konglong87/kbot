package com.konglong.kbot.automation

import com.konglong.kbot.core.automation.AutomationEngine
import com.konglong.kbot.core.session.SessionRuntime
import kotlinx.coroutines.CoroutineScope

/**
 * 系统拉起的组件（闹钟接收器、通知监听）拿不到 AppContainer，
 * 所以 [AutomationModule.start] 把它们要用的东西放在这里。进程重新创建时 Application 先于任何接收器启动，这里一定已经装好。
 */
internal class AutomationHost(
    val scope: CoroutineScope,
    val engine: AutomationEngine,
    val runtime: () -> SessionRuntime,
) {
    companion object {
        @Volatile
        var current: AutomationHost? = null
    }
}
