package com.konglong.kbot.shell.pairing

import android.content.Context
import com.konglong.kbot.shell.R
import com.konglong.kbot.shell.adb.AdbEndpoint
import com.konglong.kbot.shell.adb.NsdDiscovery
import com.konglong.kbot.shell.adb.PairingException
import com.konglong.kbot.shell.adb.ShellController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CancellationException

/** 配对引导页和通知共用的配对流程：发现配对服务、收配对码、执行配对。 */
class PairingCoordinator internal constructor(
    private val context: Context,
    private val controller: ShellController,
    private val scope: CoroutineScope,
) {
    sealed interface Phase {
        data object Idle : Phase
        data object Working : Phase
        data object Success : Phase
        data class Failed(val message: String) : Phase
    }

    private val discovery = NsdDiscovery(context)
    private val notifier = PairingNotifier(context)

    private val _phase = MutableStateFlow<Phase>(Phase.Idle)
    val phase: StateFlow<Phase> = _phase.asStateFlow()

    /** 当前发现到的配对窗口；窗口关了就是 null。 */
    private val _endpoint = MutableStateFlow<AdbEndpoint?>(null)
    val endpoint: StateFlow<AdbEndpoint?> = _endpoint.asStateFlow()

    private val _discovering = MutableStateFlow(false)
    val discovering: StateFlow<Boolean> = _discovering.asStateFlow()

    private var watch: Job? = null
    @Volatile private var notifying = false

    fun canNotify(): Boolean = notifier.canPost()

    /** 开始查找配对窗口。[notify] 为 true 时同时发出带输入框的通知。 */
    @Synchronized
    fun startDiscovery(notify: Boolean) {
        if (notify) notifying = true
        if (watch?.isActive == true) {
            if (notify) notifier.showWaiting(_endpoint.value != null)
            return
        }
        notifying = notify
        _discovering.value = true
        _phase.value = Phase.Idle
        if (notify) notifier.showWaiting(false)
        watch = scope.launch {
            try {
                withTimeoutOrNull(WATCH_MILLIS) {
                    discovery.watch(NsdDiscovery.PAIRING).collect { set ->
                        val ep = set.firstOrNull()
                        _endpoint.value = ep
                        if (notifying && _phase.value !is Phase.Working) notifier.showWaiting(ep != null)
                    }
                }
            } finally {
                _endpoint.value = null
                _discovering.value = false
            }
        }
    }

    @Synchronized
    fun stopDiscovery(clearNotification: Boolean = true) {
        watch?.cancel()
        watch = null
        if (clearNotification) notifier.cancel()
    }

    /**
     * 用 [code] 配对。目标优先用 [manual]，其次是发现到的窗口。结果放进 [phase]；
     * 来自通知时同时更新通知。
     */
    suspend fun submit(code: String, manual: AdbEndpoint? = null, fromNotification: Boolean = false) {
        if (_phase.value is Phase.Working) return
        val ep = manual ?: _endpoint.value
        val problem = when {
            !CODE.matches(code) -> context.getString(R.string.shell_err_bad_code)
            ep == null -> context.getString(R.string.shell_err_no_endpoint)
            else -> null
        }
        if (problem != null || ep == null) {
            fail(problem ?: "", fromNotification)
            return
        }
        _phase.value = Phase.Working
        if (fromNotification) notifier.showWorking()
        try {
            controller.pair(ep.host, ep.port, code)
            _phase.value = Phase.Success
            stopDiscovery(clearNotification = false)
            if (fromNotification || notifier.canPost()) notifier.showSuccess()
        } catch (e: CancellationException) {
            throw e
        } catch (e: PairingException) {
            fail(
                when (e.reason) {
                    PairingException.Reason.WRONG_CODE -> context.getString(R.string.shell_err_wrong_code)
                    PairingException.Reason.NETWORK -> context.getString(R.string.shell_err_network, e.message ?: "")
                    PairingException.Reason.PROTOCOL -> context.getString(R.string.shell_err_protocol, e.message ?: "")
                },
                fromNotification,
            )
        } catch (e: Exception) {
            fail(context.getString(R.string.shell_err_network, e.message ?: e::class.java.simpleName), fromNotification)
        }
    }

    private fun fail(message: String, fromNotification: Boolean) {
        _phase.value = Phase.Failed(message)
        if (fromNotification) {
            notifier.showFailure(message)
        }
    }

    /** 清掉上一次的结果，回到可重新输入的状态。 */
    fun resetPhase() {
        if (_phase.value !is Phase.Working) _phase.value = Phase.Idle
    }

    private companion object {
        val CODE = Regex("\\d{6}")
        const val WATCH_MILLIS = 5 * 60_000L
    }
}
