package com.konglong.kbot.shell.restore

import com.konglong.kbot.core.shell.ShellState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 系统在换 Wi‑Fi、重启之后会自己把「无线调试」关掉，后台虚拟屏就用不了了。
 * 这里的做法：拿到 shell 权限时，用 shell 给 kbot 自己授予「修改安全设置」权限；
 * 之后发现无线调试被关、而手机连着 Wi‑Fi，就自己把它重新打开，并让连接重来。
 * 用户随时可以关掉这个行为，关掉时一并收回那个权限。
 */

/** 评估一次要用到的现状。 */
data class RestoreInputs(
    /** 用户有没有开着「自动恢复」。 */
    val enabled: Boolean,
    val paired: Boolean,
    /** 当前有没有可用的 shell（授权/收回权限要靠它）。 */
    val shellReady: Boolean,
    /** kbot 现在有没有「修改安全设置」权限。 */
    val granted: Boolean,
    val wifiConnected: Boolean,
    val wirelessDebugOn: Boolean,
)

enum class RestoreStep { NOTHING, GRANT, REVOKE, ENABLE }

/** 现状 → 下一步做什么。纯函数。 */
object RestorePlanner {
    /** 在 [WINDOW_MILLIS] 内最多自动打开几次：系统要是反复关掉（比如这个 Wi‑Fi 没被允许），别和它较劲。 */
    const val MAX_ATTEMPTS = 3
    const val WINDOW_MILLIS = 10 * 60_000L

    fun step(i: RestoreInputs, recentAttempts: Int): RestoreStep = when {
        !i.enabled -> if (i.granted && i.shellReady) RestoreStep.REVOKE else RestoreStep.NOTHING
        !i.paired -> RestoreStep.NOTHING
        !i.granted -> if (i.shellReady) RestoreStep.GRANT else RestoreStep.NOTHING
        i.wirelessDebugOn -> RestoreStep.NOTHING
        !i.wifiConnected -> RestoreStep.NOTHING
        recentAttempts >= MAX_ATTEMPTS -> RestoreStep.NOTHING
        else -> RestoreStep.ENABLE
    }
}

/** 给配对页显示的状态。 */
sealed interface AutoRestoreStatus {
    /** 用户关了这个行为。 */
    data object Off : AutoRestoreStatus

    /** 还没拿到 shell 权限，授权不了；配对并连上之后会自己授权。 */
    data object NeedsShell : AutoRestoreStatus

    /** 已授权，无线调试开着，盯着。 */
    data object Watching : AutoRestoreStatus

    /** 无线调试被关了，但没连 Wi‑Fi，等连上再开。 */
    data object WaitingWifi : AutoRestoreStatus

    data object Restoring : AutoRestoreStatus

    /** 刚刚自动重新打开过（时间戳毫秒）。 */
    data class Restored(val atMillis: Long) : AutoRestoreStatus

    /** 一段时间内已经自动打开过好几次，系统还是关掉，先不再试了。 */
    data object Limited : AutoRestoreStatus

    data class Failed(val reason: String) : AutoRestoreStatus
}

/** 引擎需要的系统能力，由 Android 一侧实现，测试里换成假的。 */
interface RestorePort {
    fun hasSecurePermission(): Boolean

    /** 用 shell 授予「修改安全设置」权限，返回之后是否真的有了。 */
    suspend fun grant(): Boolean

    /** 用 shell 收回权限（尽力而为）。 */
    suspend fun revoke()

    fun wirelessDebugOn(): Boolean
    fun wifiConnected(): Boolean

    /** 打开无线调试开关；没权限或系统拒绝时返回 false。 */
    fun enableWirelessDebug(): Boolean
}

/**
 * 盯着现状，需要时授权 / 重新打开 / 收回权限。环境有变化（Wi‑Fi、无线调试开关、shell 状态、用户设置）
 * 时调用 [poke]；同一时刻只有一个评估在跑，多次 poke 合并成一次。
 */
class AutoRestoreEngine(
    private val port: RestorePort,
    private val enabled: StateFlow<Boolean>,
    private val shell: StateFlow<ShellState>,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    /** 打开开关之后等多久再确认它是不是真的开着。 */
    private val settleMillis: Long = 4_000,
    /** 重新打开成功后调用：让 shell 连接立刻再找一次，不用等下一轮重试。 */
    private val onRestored: () -> Unit = {},
) {
    private val pokes = Channel<Unit>(Channel.CONFLATED)
    private val attempts = ArrayDeque<Long>()
    private var restoring = false
    private var lastRestoredAt: Long? = null
    private var lastFailure: String? = null
    private var revokeTried = false

    private val _status = MutableStateFlow<AutoRestoreStatus>(AutoRestoreStatus.NeedsShell)
    val status: StateFlow<AutoRestoreStatus> = _status.asStateFlow()

    fun start() {
        scope.launch { enabled.collect { if (it) revokeTried = false; poke() } }
        scope.launch { shell.collect { poke() } }
        scope.launch { for (p in pokes) evaluate() }
        poke()
    }

    fun poke() {
        pokes.trySend(Unit)
    }

    private fun inputs() = RestoreInputs(
        enabled = enabled.value,
        paired = shell.value !is ShellState.NotPaired,
        shellReady = shell.value is ShellState.Ready,
        granted = port.hasSecurePermission(),
        wifiConnected = port.wifiConnected(),
        wirelessDebugOn = port.wirelessDebugOn(),
    )

    private fun recentAttempts(): Int {
        val now = clock()
        while (attempts.isNotEmpty() && now - attempts.first() >= RestorePlanner.WINDOW_MILLIS) attempts.removeFirst()
        return attempts.size
    }

    private suspend fun evaluate() {
        val before = inputs()
        // 无线调试开着且已经连上：说明环境好了（比如用户刚在弹窗里勾了「始终允许」），之前失败的次数清零，
        // 免得下次被系统关掉时还卡在「试太多次」里。
        if (before.wirelessDebugOn && before.shellReady && attempts.isNotEmpty()) {
            attempts.clear()
            lastFailure = null
        }
        when (RestorePlanner.step(before, recentAttempts())) {
            RestoreStep.GRANT -> {
                if (port.grant()) {
                    lastFailure = null
                    poke() // 有权限了，接着看要不要马上打开
                } else {
                    lastFailure = "没能授予修改安全设置的权限"
                }
            }
            RestoreStep.REVOKE -> if (!revokeTried) {
                revokeTried = true
                port.revoke()
            }
            RestoreStep.ENABLE -> enable()
            RestoreStep.NOTHING -> Unit
        }
        publish(inputs())
    }

    private suspend fun enable() {
        restoring = true
        publish(inputs())
        attempts.addLast(clock())
        try {
            val wrote = port.enableWirelessDebug()
            if (wrote) delay(settleMillis)
            if (port.wirelessDebugOn()) {
                lastRestoredAt = clock()
                lastFailure = null
                onRestored()
            } else {
                lastFailure = if (wrote) "已发出打开请求，但系统没有打开（这个 Wi‑Fi 可能还没被允许无线调试）" else "没有权限修改安全设置"
            }
        } finally {
            restoring = false
        }
    }

    private fun publish(i: RestoreInputs) {
        _status.value = when {
            !i.enabled -> AutoRestoreStatus.Off
            restoring -> AutoRestoreStatus.Restoring
            !i.granted -> lastFailure?.let { AutoRestoreStatus.Failed(it) } ?: AutoRestoreStatus.NeedsShell
            i.wirelessDebugOn -> lastRestoredAt?.let { AutoRestoreStatus.Restored(it) } ?: AutoRestoreStatus.Watching
            !i.wifiConnected -> AutoRestoreStatus.WaitingWifi
            recentAttempts() >= RestorePlanner.MAX_ATTEMPTS -> AutoRestoreStatus.Limited
            else -> lastFailure?.let { AutoRestoreStatus.Failed(it) } ?: AutoRestoreStatus.Watching
        }
    }
}
