package com.konglong.kbot.device

import android.content.Context
import com.konglong.kbot.core.event.EventBus
import com.konglong.kbot.core.screen.ActionOutcome
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.ScreenAction
import com.konglong.kbot.core.screen.ScreenActuator
import com.konglong.kbot.core.screen.ScreenCapturer
import com.konglong.kbot.core.screen.ScreenReader
import com.konglong.kbot.core.screen.ScreenSnapshot
import com.konglong.kbot.core.screen.Screenshot
import com.konglong.kbot.core.screen.SensitivityClassifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * :device 对外的入口，由 :app 的 AppContainer 构造。构造函数和下面这些属性的类型不要改。
 * W3 负责把桩换成真实实现（无障碍读屏、手势、系统截屏、悬浮条、前台服务）。
 */
class DeviceModule(
    context: Context,
    private val scope: CoroutineScope,
    private val events: EventBus,
    /** 悬浮条上点「停止」时调用。 */
    private val stopSession: (sessionId: String) -> Unit,
) {
    private val appContext = context.applicationContext

    /** 无障碍服务是否已开启并连上。 */
    val accessibilityEnabled: StateFlow<Boolean> = MutableStateFlow(false)

    /** 主屏和虚拟屏的读屏（无障碍，按 displayId 取窗口）。 */
    val screenReader: ScreenReader = object : ScreenReader {
        override suspend fun read(target: DisplayTarget): ScreenSnapshot = TODO("W3 实现")
    }

    /** 主屏的动作执行（无障碍手势 + 启动 App）。 */
    val mainActuator: ScreenActuator = object : ScreenActuator {
        override suspend fun perform(target: DisplayTarget, action: ScreenAction): ActionOutcome = TODO("W3 实现")
    }

    /** 主屏截屏（无障碍 takeScreenshot，API 30+）。 */
    val mainCapturer: ScreenCapturer = object : ScreenCapturer {
        override suspend fun capture(target: DisplayTarget): Screenshot? = null
    }

    val sensitivityClassifier: SensitivityClassifier = SensitivityClassifier { _, _ -> null }

    /** 应用启动时调用一次：开始监听事件，按需显示悬浮进度条、启停前台服务。 */
    fun start() {}
}
