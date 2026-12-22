package com.konglong.kbot.core.session

import com.konglong.kbot.core.screen.DisplayTarget
import kotlinx.serialization.Serializable

/** session 状态。 */
@Serializable
enum class SessionState {
    /** 空闲：没在跑，等用户发话。新建和被用户停止后都是这个状态。 */
    IDLE,
    /** 运行中：智能体循环在跑（包括排队等屏）。 */
    RUNNING,
    /** 等你确认：碰到敏感操作，等用户点同意或拒绝。 */
    AWAITING_CONFIRMATION,
    /** 已完成：最近一轮正常结束。 */
    COMPLETED,
    /** 失败：最近一轮出错或被迫停下（步数上限、没进展等）。 */
    FAILED,
}

/** session 在哪块屏上干活。VIRTUAL 时运行时会为它建一块专属虚拟屏。 */
@Serializable
enum class DisplayMode { MAIN, VIRTUAL }

/** 一个 session = 属于某个 bot 的一个独立任务线程。 */
@Serializable
data class Session(
    val id: String,
    val botId: String,
    val title: String,
    val state: SessionState = SessionState.IDLE,
    val displayMode: DisplayMode = DisplayMode.MAIN,
    val pinned: Boolean = false,
    val archived: Boolean = false,
    /** 最近一条消息的摘要，给列表页用。 */
    val lastPreview: String = "",
    /** 最近一次失败或停下的原因，给用户看。 */
    val lastError: String? = null,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
)

/** 驱动状态机的输入。 */
sealed interface SessionInput {
    data object Start : SessionInput
    data object NeedConfirmation : SessionInput
    data object ConfirmationResolved : SessionInput
    data object Finish : SessionInput
    data class Fail(val reason: String) : SessionInput
    data object Stop : SessionInput
}

/**
 * 纯函数状态机。返回 null 表示该输入在当前状态下不合法（调用方应忽略并记日志）。
 *
 * IDLE/COMPLETED/FAILED --Start--> RUNNING
 * RUNNING --NeedConfirmation--> AWAITING_CONFIRMATION --ConfirmationResolved--> RUNNING
 * RUNNING --Finish--> COMPLETED
 * RUNNING/AWAITING_CONFIRMATION --Fail--> FAILED
 * RUNNING/AWAITING_CONFIRMATION --Stop--> IDLE
 */
object SessionStateMachine {
    fun next(state: SessionState, input: SessionInput): SessionState? = when (input) {
        SessionInput.Start -> when (state) {
            SessionState.IDLE, SessionState.COMPLETED, SessionState.FAILED -> SessionState.RUNNING
            else -> null
        }
        SessionInput.NeedConfirmation -> if (state == SessionState.RUNNING) SessionState.AWAITING_CONFIRMATION else null
        SessionInput.ConfirmationResolved -> if (state == SessionState.AWAITING_CONFIRMATION) SessionState.RUNNING else null
        SessionInput.Finish -> if (state == SessionState.RUNNING) SessionState.COMPLETED else null
        is SessionInput.Fail -> if (state.isActive) SessionState.FAILED else null
        SessionInput.Stop -> if (state.isActive) SessionState.IDLE else null
    }
}

val SessionState.isActive: Boolean
    get() = this == SessionState.RUNNING || this == SessionState.AWAITING_CONFIRMATION

/** 发给 session 的用户输入。 */
data class UserTurn(val text: String, val images: List<com.konglong.kbot.core.model.ContentBlock.Image> = emptyList(), val allowTools: Boolean = true)

/**
 * session 运行时：把仓库、智能体循环、状态机、屏幕仲裁串起来。应用级单例，生命周期跟进程一样长。
 * 界面只通过它驱动 session，通过 [com.konglong.kbot.core.event.EventBus] 和仓库的 Flow 观察结果。
 */
interface SessionRuntime {
    /** 发一句话并开始一轮运行。session 正在运行时返回 false（界面应先让用户停止或等待）。 */
    suspend fun send(sessionId: String, turn: UserTurn): Boolean

    /** 停止该 session 当前的运行（取消协程、释放屏幕），状态回到 IDLE。 */
    fun stop(sessionId: String)

    /** 回答一个确认请求。 */
    fun resolveConfirmation(requestId: String, decision: com.konglong.kbot.core.confirm.ConfirmationDecision)

    /** 该 session 当前绑定的屏（VIRTUAL 模式下虚拟屏建好之后才有）。 */
    fun displayOf(sessionId: String): DisplayTarget?
}
