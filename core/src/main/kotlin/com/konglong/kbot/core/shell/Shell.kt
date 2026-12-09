package com.konglong.kbot.core.shell

import kotlinx.coroutines.flow.StateFlow

/** shell 权限的状态。 */
sealed interface ShellState {
    /** 从没配对过。 */
    data object NotPaired : ShellState
    /** 配对过，正在连接或等用户打开无线调试。 */
    data class Connecting(val note: String) : ShellState
    data object Ready : ShellState
    data class Error(val message: String) : ShellState
}

data class ShellResult(val exitCode: Int, val stdout: String, val stderr: String) {
    val ok: Boolean get() = exitCode == 0
}

/** 以 shell 用户身份执行命令。由 :shell 通过无线调试连接本机 adbd 实现。 */
interface ShellAccess {
    val state: StateFlow<ShellState>
    /** 未就绪时尝试连接；连不上抛 IllegalStateException。 */
    suspend fun exec(command: String, timeoutMillis: Long = 15_000): ShellResult
}
