package com.konglong.kbot.shell.adb

import android.content.Context
import com.konglong.kbot.core.shell.ShellAccess
import com.konglong.kbot.core.shell.ShellResult
import com.konglong.kbot.core.shell.ShellState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.cancellation.CancellationException

/**
 * 无线调试连接的总管：持久化配对记录，后台保持到本机 adbd 的连接（断线自动重连），
 * 并把状态如实写进 [state]。
 */
class ShellController(context: Context, private val scope: CoroutineScope) : ShellAccess {
    private val store = IdentityStore(context)
    private val discovery = NsdDiscovery(context)

    private val _state = MutableStateFlow<ShellState>(if (store.paired) ShellState.Connecting("正在连接无线调试") else ShellState.NotPaired)
    override val state: StateFlow<ShellState> = _state.asStateFlow()

    @Volatile private var session: AdbSession? = null
    private var loop: Job? = null

    /** 手动指定的连接端点（调试用）；为空就靠 mDNS 发现。 */
    @Volatile internal var manualConnect: AdbEndpoint? = null

    val isPaired: Boolean get() = store.paired

    /** 应用启动时调用：有配对记录就开始后台连接。 */
    @Synchronized
    fun start() {
        if (store.paired) startLoop()
    }

    @Synchronized
    private fun startLoop() {
        if (loop?.isActive == true) return
        loop = scope.launch { connectLoop() }
    }

    /** 用户点「重试」时调用：立刻再找一次。 */
    @Synchronized
    fun reconnectNow() {
        if (!store.paired) return
        loop?.cancel()
        session?.close()
        loop = null
        _state.value = ShellState.Connecting("正在重新连接")
        startLoop()
    }

    /** 配对：成功后记录并开始连接；失败抛 [PairingException]。 */
    suspend fun pair(host: String, port: Int, code: String) {
        val identity = store.loadOrCreate()
        PairingClient(identity).pair(host, port, code)
        store.paired = true
        _state.value = ShellState.Connecting("配对成功，正在连接")
        reconnectNow()
    }

    /** 忘掉配对：断开、删除本机身份。之后要重新配对。 */
    @Synchronized
    fun unpair() {
        loop?.cancel()
        loop = null
        session?.close()
        session = null
        store.forget()
        _state.value = ShellState.NotPaired
    }

    override suspend fun exec(command: String, timeoutMillis: Long): ShellResult {
        val s = awaitSession()
        return try {
            s.exec(command, timeoutMillis)
        } catch (e: java.io.IOException) {
            throw IllegalStateException("shell 命令失败: ${e.message}", e)
        }
    }

    /** 同 [exec]，stdout 保持原始字节。 */
    internal suspend fun execRaw(command: String, timeoutMillis: Long): AdbSession.RawResult {
        val s = awaitSession()
        return try {
            s.execRaw(command, timeoutMillis)
        } catch (e: java.io.IOException) {
            throw IllegalStateException("shell 命令失败: ${e.message}", e)
        }
    }

    /** 拿到一个可用会话；就绪前最多等一会儿，等不到抛 [IllegalStateException]。 */
    internal suspend fun awaitSession(): AdbSession {
        session?.takeIf { it.isOpen }?.let { return it }
        if (_state.value is ShellState.NotPaired) throw IllegalStateException("还没有配对无线调试")
        start()
        withTimeoutOrNull(WAIT_READY_MILLIS) { _state.first { it is ShellState.Ready || it is ShellState.Error || it is ShellState.NotPaired } }
        session?.takeIf { it.isOpen }?.let { return it }
        throw IllegalStateException(describe(_state.value))
    }

    private fun describe(s: ShellState) = when (s) {
        ShellState.NotPaired -> "还没有配对无线调试"
        is ShellState.Connecting -> "无线调试尚未连上：${s.note}"
        ShellState.Ready -> "连接刚刚断开"
        is ShellState.Error -> s.message
    }

    private suspend fun connectLoop() {
        val identity = store.loadOrCreate()
        val connector = AdbConnector(identity)
        while (scope.isActive) {
            try {
                _state.value = ShellState.Connecting("正在查找无线调试服务")
                val endpoint = manualConnect ?: discovery.firstOf(NsdDiscovery.CONNECT, DISCOVER_MILLIS)
                if (endpoint == null || !LocalAddress.isLocal(endpoint.host)) {
                    _state.value = ShellState.Connecting("没找到无线调试服务：请连上 Wi‑Fi 并在开发者选项里打开「无线调试」")
                    delay(RETRY_MILLIS)
                    continue
                }
                _state.value = ShellState.Connecting("正在连接 ${endpoint.host}:${endpoint.port}")
                val closed = CompletableDeferred<Throwable?>()
                val s = connectAny(connector, endpoint) { closed.complete(it) }
                session = s
                _state.value = ShellState.Ready
                closed.await()
                session = null
                _state.value = ShellState.Connecting("连接已断开，正在重连")
                delay(1_500)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AdbConnectException) {
                session = null
                if (e.reason == AdbConnectException.Reason.NOT_AUTHORIZED) {
                    _state.value = ShellState.Error("设备不再认这台手机的配对记录，请重新配对")
                    return
                }
                _state.value = ShellState.Connecting(e.message ?: "连接失败，稍后重试")
                delay(RETRY_MILLIS)
            } catch (e: Exception) {
                session = null
                _state.value = ShellState.Connecting("连接失败：${e.message}")
                delay(RETRY_MILLIS)
            }
        }
    }

    /** 先连发现到的地址，不行再试本机回环（adbd 两边都监听）。 */
    private suspend fun connectAny(connector: AdbConnector, ep: AdbEndpoint, onClosed: (Throwable?) -> Unit): AdbSession {
        val hosts = listOf(ep.host, "127.0.0.1").distinct()
        var last: AdbConnectException? = null
        for (h in hosts) {
            try {
                return connector.connect(h, ep.port, scope, onClosed)
            } catch (e: AdbConnectException) {
                if (e.reason != AdbConnectException.Reason.UNREACHABLE) throw e
                last = e
            }
        }
        throw last!!
    }

    private companion object {
        const val WAIT_READY_MILLIS = 12_000L
        const val DISCOVER_MILLIS = 10_000L
        const val RETRY_MILLIS = 4_000L
    }
}
