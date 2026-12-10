package com.konglong.kbot.shell

import android.content.Context
import com.konglong.kbot.core.screen.ScreenActuator
import com.konglong.kbot.core.screen.ScreenCapturer
import com.konglong.kbot.core.screen.VirtualDisplayHost
import com.konglong.kbot.core.shell.ShellAccess
import com.konglong.kbot.shell.adb.ShellController
import com.konglong.kbot.shell.display.HostClient
import com.konglong.kbot.shell.pairing.PairingCoordinator
import com.konglong.kbot.shell.restore.WifiDebugRestorer
import com.konglong.kbot.shell.display.ShellInputActuator
import com.konglong.kbot.shell.display.ShellScreenCapturer
import com.konglong.kbot.shell.display.ShellVirtualDisplays
import kotlinx.coroutines.CoroutineScope

/**
 * :shell 对外的入口，由 :app 的 AppContainer 构造。构造函数和下面这些属性的类型不要改。
 * W4 负责：无线调试配对与连接、shell 命令、注入输入、虚拟屏。
 */
class ShellModule(context: Context, private val scope: CoroutineScope) {
    private val appContext = context.applicationContext

    internal val controller = ShellController(appContext, scope)

    val shell: ShellAccess = controller

    internal val pairing = PairingCoordinator(appContext, controller, scope)

    /** 无线调试被系统关掉后自动重新打开（配对页能看状态、能关）。 */
    internal val autoRestore = WifiDebugRestorer(appContext, controller, scope)

    private val hostClient = HostClient(appContext, controller)
    private val displays = ShellVirtualDisplays(controller, hostClient)

    val virtualDisplays: VirtualDisplayHost = displays

    /** 任意屏（主要给虚拟屏）的注入输入执行器。 */
    val shellActuator: ScreenActuator = ShellInputActuator(controller, hostClient, displays)

    /** 虚拟屏从小进程取图，主屏用 screencap。 */
    val shellCapturer: ScreenCapturer = ShellScreenCapturer(controller, hostClient)

    /** 应用启动时调用一次：有配对记录就后台自动重连。 */
    fun start() {
        current = this
        controller.start()
        autoRestore.start()
    }

    internal companion object {
        /** 给通知回复、调试广播这类拿不到容器的入口用；应用启动时由 [start] 登记。 */
        @Volatile var current: ShellModule? = null
    }
}
