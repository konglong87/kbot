package com.konglong.kbot.remote

import android.content.Context
import com.konglong.kbot.core.event.EventBus
import com.konglong.kbot.core.repo.BotRepository
import com.konglong.kbot.core.repo.MessageRepository
import com.konglong.kbot.core.repo.SessionRepository
import com.konglong.kbot.core.screen.DisplayArbiter
import com.konglong.kbot.core.screen.ScreenControllerFactory
import com.konglong.kbot.core.session.SessionRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** 电脑端遥控服务的状态。 */
sealed interface RemoteState {
    data object Off : RemoteState
    /** 正在局域网里提供服务：[url] 给电脑浏览器打开，[pairingCode] 首次连接时在网页上输入。 */
    data class Serving(val url: String, val pairingCode: String, val connectedClients: Int) : RemoteState
    data class Error(val message: String) : RemoteState
}

/** 一台配对过的电脑。 */
data class RemoteClient(val id: String, val name: String, val pairedAtMillis: Long, val lastSeenAtMillis: Long?)

/**
 * :remote 对外的入口，由 :app 的 AppContainer 构造。构造函数和下面这些公开成员的签名不要改。
 * W12 负责：手机在局域网里开一个服务，电脑浏览器用配对码连上后，能看对话、发消息、看任务看板、停止和确认任务、看虚拟屏画面。
 */
class RemoteModule(
    context: Context,
    private val scope: CoroutineScope,
    private val bots: BotRepository,
    private val sessions: SessionRepository,
    private val messages: MessageRepository,
    private val events: EventBus,
    private val arbiter: DisplayArbiter,
    private val screens: ScreenControllerFactory,
    /** 运行时是懒加载的，用的时候再取。 */
    private val runtime: () -> SessionRuntime,
) {
    private val appContext = context.applicationContext

    val state: StateFlow<RemoteState> = MutableStateFlow(RemoteState.Off)
    val clients: StateFlow<List<RemoteClient>> = MutableStateFlow(emptyList())

    /** 打开服务（用户在设置里手动打开）。 */
    fun startServing() {}

    fun stopServing() {}

    /** 换一个新的配对码，旧的立即失效（已配对的电脑不受影响）。 */
    fun refreshPairingCode() {}

    /** 取消某台电脑的配对，它的连接立即断开。 */
    fun revoke(clientId: String) {}

    /** 应用启动时调用一次。默认不自动开服务。 */
    fun start() {}
}
