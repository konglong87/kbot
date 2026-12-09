package com.konglong.kbot.shell

import android.content.Context
import com.konglong.kbot.core.screen.ActionOutcome
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.ScreenAction
import com.konglong.kbot.core.screen.ScreenActuator
import com.konglong.kbot.core.screen.ScreenCapturer
import com.konglong.kbot.core.screen.Screenshot
import com.konglong.kbot.core.screen.VirtualDisplayHandle
import com.konglong.kbot.core.screen.VirtualDisplayHost
import com.konglong.kbot.core.screen.VirtualDisplaySpec
import com.konglong.kbot.core.shell.ShellAccess
import com.konglong.kbot.core.shell.ShellResult
import com.konglong.kbot.core.shell.ShellState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * :shell 对外的入口，由 :app 的 AppContainer 构造。构造函数和下面这些属性的类型不要改。
 * W4 负责：无线调试配对与连接、shell 命令、注入输入、虚拟屏。
 */
class ShellModule(context: Context, private val scope: CoroutineScope) {
    private val appContext = context.applicationContext

    val shell: ShellAccess = object : ShellAccess {
        override val state: StateFlow<ShellState> = MutableStateFlow(ShellState.NotPaired)
        override suspend fun exec(command: String, timeoutMillis: Long): ShellResult = TODO("W4 实现")
    }

    val virtualDisplays: VirtualDisplayHost = object : VirtualDisplayHost {
        override suspend fun isAvailable() = false
        override suspend fun create(spec: VirtualDisplaySpec): VirtualDisplayHandle = TODO("W4 实现")
        override suspend fun release(displayId: Int) {}
        override suspend fun launchApp(displayId: Int, packageName: String): ActionOutcome = TODO("W4 实现")
    }

    /** 任意屏（主要给虚拟屏）的注入输入执行器。 */
    val shellActuator: ScreenActuator = object : ScreenActuator {
        override suspend fun perform(target: DisplayTarget, action: ScreenAction): ActionOutcome = TODO("W4 实现")
    }

    /** 用 screencap 截任意屏。 */
    val shellCapturer: ScreenCapturer = object : ScreenCapturer {
        override suspend fun capture(target: DisplayTarget): Screenshot? = null
    }

    /** 应用启动时调用一次：有配对记录就后台自动重连。 */
    fun start() {}
}
