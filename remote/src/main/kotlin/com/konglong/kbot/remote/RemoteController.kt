package com.konglong.kbot.remote

import com.konglong.kbot.core.event.EventBus
import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.repo.BotRepository
import com.konglong.kbot.core.repo.MessageRepository
import com.konglong.kbot.core.repo.SessionQuery
import com.konglong.kbot.core.repo.SessionRepository
import com.konglong.kbot.core.screen.DisplayArbiter
import com.konglong.kbot.core.screen.ScreenControllerFactory
import com.konglong.kbot.core.session.SessionRuntime
import com.konglong.kbot.remote.api.AssetSource
import com.konglong.kbot.remote.api.EventEncoder
import com.konglong.kbot.remote.api.LiveState
import com.konglong.kbot.remote.api.RemoteApi
import com.konglong.kbot.remote.api.ScreenshotScaler
import com.konglong.kbot.remote.api.ScreenshotService
import com.konglong.kbot.remote.auth.ClientStore
import com.konglong.kbot.remote.auth.RemoteAuth
import com.konglong.kbot.remote.server.LanServer
import com.konglong.kbot.remote.server.WsHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import java.net.InetAddress

/** 和 Android 系统打交道的部分，抽出来是为了让开关、断网停止这些逻辑能在电脑上测。 */
interface RemotePlatform {
    /** 当前 Wi‑Fi 的局域网地址；没连 Wi‑Fi 返回 null。 */
    fun lanAddress(): InetAddress?

    /** Wi‑Fi 地址变化或断开时回调。返回的对象用来取消监听。 */
    fun watchNetwork(onChanged: () -> Unit): AutoCloseable

    /** 起前台服务保活（带通知），[url] 显示在通知里。 */
    fun startKeepAlive(url: String)

    fun stopKeepAlive()

    /** 调试包才额外监听 127.0.0.1，方便 adb forward 验收。 */
    val debuggable: Boolean
}

/** 开关、状态、配对和服务生命周期。[RemoteModule] 只是它加上 Android 实现的外壳。 */
internal class RemoteController(
    private val scope: CoroutineScope,
    private val bots: BotRepository,
    private val sessions: SessionRepository,
    private val messages: MessageRepository,
    private val events: EventBus,
    private val arbiter: DisplayArbiter,
    private val screens: ScreenControllerFactory,
    private val runtime: () -> SessionRuntime,
    private val platform: RemotePlatform,
    store: ClientStore,
    private val assets: AssetSource,
    private val scaler: ScreenshotScaler,
    private val clock: () -> Long = System::currentTimeMillis,
    private val preferredPort: Int = DEFAULT_PORT,
) {
    private val auth = RemoteAuth(store, clock)
    private val hub = WsHub()
    private val lock = Any()
    /** 启动过程排队进行：上一次被取消的启动先收拾干净，再开始新的。 */
    private val startLock = Any()

    private val _state = MutableStateFlow<RemoteState>(RemoteState.Off)
    val state: StateFlow<RemoteState> = _state.asStateFlow()
    val clients: StateFlow<List<RemoteClient>> get() = auth.clients

    private class Running(val server: LanServer, val job: Job, val network: AutoCloseable, val screenshots: ScreenshotService)

    private var running: Running? = null
    private var starting = false
    private var startGeneration = 0L

    fun load() = auth.load()

    fun startServing() {
        val generation = synchronized(lock) {
            if (running != null || starting) return
            starting = true
            ++startGeneration
        }
        scope.launch(Dispatchers.IO) {
            try {
                synchronized(startLock) { if (synchronized(lock) { startGeneration == generation }) doStart(generation) }
            } finally {
                synchronized(lock) {
                    if (startGeneration == generation) starting = false
                }
            }
        }
    }

    private fun doStart(generation: Long) {
        val address = platform.lanAddress()
        if (address == null) {
            _state.value = RemoteState.Error("没有连接 Wi‑Fi，无法开启电脑端遥控")
            return
        }
        auth.refreshCode()
        val job = SupervisorJob(scope.coroutineContext[Job])
        val serveScope = CoroutineScope(scope.coroutineContext + job)
        val screenshots = ScreenshotService(screens, runtime, scaler, clock)
        val live = LiveState()
        val api = RemoteApi(bots, sessions, messages, arbiter, runtime, auth, live, screenshots, assets, clock)
        val server = LanServer(serveScope, api, hub, auth, listenLoopback = platform.debuggable)
        val port = try {
            server.start(address, preferredPort)
        } catch (e: Exception) {
            job.cancel()
            _state.value = RemoteState.Error("无法启动服务：端口被占用或没有权限")
            return
        }
        val url = "http://${formatHost(address)}:$port/"

        serveScope.launch {
            events.events.collect { e ->
                live.onEvent(e)
                if (e is KbotEvent.DisplayOccupancyChanged) screenshots.clear()
                EventEncoder.encode(e)?.let(hub::broadcast)
            }
        }
        serveScope.launch {
            // session 列表有变化（新建、改名、置顶、归档）就提醒网页刷新；短时间内的多次变化合并成一次
            sessions.observe(SessionQuery(includeArchived = true)).conflate().collect {
                hub.broadcast(EventEncoder.simple("sessions_changed"))
                delay(300)
            }
        }
        serveScope.launch {
            // 配对码放满 5 分钟没人用就自动换新
            while (true) {
                delay(15_000)
                auth.expireCodeIfNeeded()
            }
        }
        val network = platform.watchNetwork {
            val now = platform.lanAddress()
            if (now == null || now.hostAddress != address.hostAddress) {
                stopInternal(RemoteState.Error("Wi‑Fi 已断开或更换，电脑端遥控已自动关闭"))
            }
        }
        platform.startKeepAlive(url)
        val session = Running(server, job, network, screenshots)
        val accepted = synchronized(lock) {
            if (startGeneration != generation) false
            else {
                running = session
                // Publish Serving only after the startup gate is open. Observers can restart immediately.
                starting = false
                true
            }
        }
        if (!accepted) {
            runCatching { network.close() }
            job.cancel()
            server.stop()
            screenshots.clear()
            platform.stopKeepAlive()
            return
        }
        // Catch an address change between listener registration and publication.
        if (platform.lanAddress()?.hostAddress != address.hostAddress) {
            stopInternal(RemoteState.Error("Wi‑Fi 已断开或更换，电脑端遥控已自动关闭"))
            return
        }
        val published = synchronized(lock) {
            if (running !== session || startGeneration != generation) false
            else {
                _state.value = RemoteState.Serving(url, auth.pairingCode.value, hub.count.value, auth.pairingPaused.value)
                true
            }
        }
        if (!published) return
        // Ignore late emissions from a service that was stopped or replaced.
        serveScope.launch {
            combine(auth.pairingCode, hub.count, auth.pairingPaused) { code, n, paused -> RemoteState.Serving(url, code, n, paused) }
                .collect { next -> synchronized(lock) { if (running === session) _state.value = next } }
        }
    }

    fun stopServing() = stopInternal(RemoteState.Off)

    private fun stopInternal(finalState: RemoteState) {
        val r = synchronized(lock) {
            // 还在启动的那一次也作废，它跑到登记那一步会发现自己过期了，自己收尾
            startGeneration++
            starting = false
            running.also {
                running = null
                if (it != null || finalState !is RemoteState.Off) _state.value = finalState
            }
        }
        if (r != null) {
            runCatching { r.network.close() }
            r.job.cancel()
            r.server.stop()
            r.screenshots.clear()
            platform.stopKeepAlive()
        }
    }

    fun refreshPairingCode() = auth.refreshCode()

    fun revoke(clientId: String) {
        if (auth.revoke(clientId)) hub.disconnect(clientId)
    }

    companion object {
        const val DEFAULT_PORT = 8765

        fun formatHost(a: InetAddress): String = a.hostAddress.orEmpty().substringBefore('%').let { if (it.contains(':')) "[$it]" else it }
    }
}
