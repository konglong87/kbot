package com.konglong.kbot.shell.restore

import com.konglong.kbot.core.shell.ShellState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class RestorePlannerTest {
    private val base = RestoreInputs(enabled = true, paired = true, shellReady = true, granted = true, wifiConnected = true, wirelessDebugOn = false)

    private fun step(i: RestoreInputs, attempts: Int = 0) = RestorePlanner.step(i, attempts)

    @Test
    fun `已授权、无线调试被关、连着 Wi-Fi 就重新打开`() = assertEquals(RestoreStep.ENABLE, step(base))

    @Test
    fun `无线调试还开着就什么都不做`() = assertEquals(RestoreStep.NOTHING, step(base.copy(wirelessDebugOn = true)))

    @Test
    fun `没连 Wi-Fi 不打开，等连上`() = assertEquals(RestoreStep.NOTHING, step(base.copy(wifiConnected = false)))

    @Test
    fun `还没有权限：有 shell 就授权，没有就等`() {
        assertEquals(RestoreStep.GRANT, step(base.copy(granted = false)))
        assertEquals(RestoreStep.NOTHING, step(base.copy(granted = false, shellReady = false)))
    }

    @Test
    fun `没配对时什么都不做`() = assertEquals(RestoreStep.NOTHING, step(base.copy(paired = false, shellReady = false, granted = false)))

    @Test
    fun `用户关了这个行为：不授权不打开，已授权且有 shell 就收回权限`() {
        assertEquals(RestoreStep.NOTHING, step(base.copy(enabled = false, granted = false)))
        assertEquals(RestoreStep.REVOKE, step(base.copy(enabled = false)))
        assertEquals(RestoreStep.NOTHING, step(base.copy(enabled = false, shellReady = false)))
    }

    @Test
    fun `短时间内试了太多次就不再试`() {
        assertEquals(RestoreStep.ENABLE, step(base, RestorePlanner.MAX_ATTEMPTS - 1))
        assertEquals(RestoreStep.NOTHING, step(base, RestorePlanner.MAX_ATTEMPTS))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class AutoRestoreEngineTest {
    private class FakePort : RestorePort {
        var granted = false
        var debugOn = true
        var wifi = true
        /** 打开请求发出后系统是否真的打开。 */
        var systemAccepts = true
        var grantWorks = true
        var grantCalls = 0
        var revokeCalls = 0
        var enableCalls = 0

        override fun hasSecurePermission() = granted
        override suspend fun grant(): Boolean { grantCalls++; if (grantWorks) granted = true; return granted }
        override suspend fun revoke() { revokeCalls++; granted = false }
        override fun wirelessDebugOn() = debugOn
        override fun wifiConnected() = wifi
        override fun enableWirelessDebug(): Boolean {
            enableCalls++
            if (!granted) return false
            if (systemAccepts) debugOn = true
            return true
        }
    }

    private val port = FakePort()
    private val enabled = MutableStateFlow(true)
    private val shell = MutableStateFlow<ShellState>(ShellState.Ready)
    private var reconnects = 0

    private fun TestScope.engine(): AutoRestoreEngine = AutoRestoreEngine(
        port, enabled, shell, backgroundScope,
        clock = { currentTime }, settleMillis = 1_000, onRestored = { reconnects++ },
    ).also { it.start(); runCurrent() }

    @Test
    fun `连上 shell 就自动授权，授权后无线调试开着就进入盯着状态`() = runTest {
        val e = engine()
        assertEquals(1, port.grantCalls)
        assertTrue(port.granted)
        assertEquals(AutoRestoreStatus.Watching, e.status.value)
        assertEquals(0, port.enableCalls)
    }

    @Test
    fun `没连上 shell 时不授权，状态是等 shell；连上后才授权`() = runTest {
        shell.value = ShellState.Connecting("正在连接")
        val e = engine()
        assertEquals(0, port.grantCalls)
        assertEquals(AutoRestoreStatus.NeedsShell, e.status.value)
        shell.value = ShellState.Ready
        runCurrent()
        assertEquals(1, port.grantCalls)
    }

    @Test
    fun `授权失败会显示原因，不会反复重试`() = runTest {
        port.grantWorks = false
        val e = engine()
        runCurrent()
        assertEquals(1, port.grantCalls)
        assertIs<AutoRestoreStatus.Failed>(e.status.value)
    }

    @Test
    fun `无线调试被系统关掉且连着 Wi-Fi：自动打开，确认打开后重连并显示已自动恢复`() = runTest {
        port.granted = true
        val e = engine()
        port.debugOn = false
        e.poke()
        runCurrent()
        assertEquals(1, port.enableCalls)
        assertEquals(AutoRestoreStatus.Restoring, e.status.value)
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(1, reconnects)
        assertIs<AutoRestoreStatus.Restored>(e.status.value)
    }

    @Test
    fun `没连 Wi-Fi 时先等着，连上之后才打开`() = runTest {
        port.granted = true
        val e = engine()
        port.debugOn = false
        port.wifi = false
        e.poke()
        runCurrent()
        assertEquals(0, port.enableCalls)
        assertEquals(AutoRestoreStatus.WaitingWifi, e.status.value)
        port.wifi = true
        e.poke()
        runCurrent()
        assertEquals(1, port.enableCalls)
    }

    @Test
    fun `系统不肯打开：显示失败，反复被关最多试三次，过了窗口再试`() = runTest {
        port.granted = true
        port.systemAccepts = false
        val e = engine()
        port.debugOn = false
        repeat(5) {
            e.poke()
            runCurrent()
            advanceTimeBy(1_001)
            runCurrent()
        }
        assertEquals(RestorePlanner.MAX_ATTEMPTS, port.enableCalls)
        assertEquals(AutoRestoreStatus.Limited, e.status.value)

        advanceTimeBy(RestorePlanner.WINDOW_MILLIS)
        port.systemAccepts = true
        e.poke()
        runCurrent()
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(RestorePlanner.MAX_ATTEMPTS + 1, port.enableCalls)
        assertIs<AutoRestoreStatus.Restored>(e.status.value)
    }

    @Test
    fun `试太多次被限住后，用户手动打开且重新连上，次数清零，下次被关能马上自动恢复`() = runTest {
        port.granted = true
        port.systemAccepts = false
        val e = engine()
        port.debugOn = false
        repeat(4) {
            e.poke()
            runCurrent()
            advanceTimeBy(1_001)
            runCurrent()
        }
        assertEquals(AutoRestoreStatus.Limited, e.status.value)

        // 用户在系统弹窗里勾了「始终允许」并手动打开，kbot 重新连上
        port.systemAccepts = true
        port.debugOn = true
        shell.value = ShellState.Connecting("重连")
        runCurrent()
        shell.value = ShellState.Ready
        runCurrent()

        // 系统又把它关掉：不用等十分钟窗口，马上自动恢复
        val before = port.enableCalls
        port.debugOn = false
        e.poke()
        runCurrent()
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(before + 1, port.enableCalls)
        assertIs<AutoRestoreStatus.Restored>(e.status.value)
    }

    @Test
    fun `用户关掉这个行为：不再自动打开，并收回权限`() = runTest {
        port.granted = true
        val e = engine()
        enabled.value = false
        runCurrent()
        assertEquals(1, port.revokeCalls)
        assertEquals(AutoRestoreStatus.Off, e.status.value)
        port.debugOn = false
        e.poke()
        runCurrent()
        assertEquals(0, port.enableCalls)
        assertEquals(1, port.revokeCalls)
    }

    @Test
    fun `关掉之后再打开：重新授权`() = runTest {
        val e = engine()
        enabled.value = false
        runCurrent()
        assertEquals(1, port.revokeCalls)
        enabled.value = true
        runCurrent()
        assertEquals(2, port.grantCalls)
        assertEquals(AutoRestoreStatus.Watching, e.status.value)
    }

    @Test
    fun `没配对时状态是等 shell，什么都不做`() = runTest {
        shell.value = ShellState.NotPaired
        val e = engine()
        assertEquals(0, port.grantCalls)
        assertEquals(0, port.enableCalls)
        assertEquals(AutoRestoreStatus.NeedsShell, e.status.value)
    }
}
