package com.konglong.kbot.core.event

import com.konglong.kbot.core.confirm.ConfirmationRequest
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.screen.DisplayOccupancy
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.session.SessionState
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.filter

/**
 * 进程内事件。持久化的东西（消息、session 状态）以仓库为准，事件只用来做实时刷新：
 * 流式文字、工具进度、悬浮条、确认弹窗。
 */
sealed interface KbotEvent {
    /** 不属于某个 session 的事件（如屏幕占用变化）为 null。 */
    val sessionId: String?

    data class StateChanged(override val sessionId: String, val from: SessionState, val to: SessionState, val reason: String? = null) : KbotEvent

    /** 助手正在生成的文字片段。一轮里可能有多段（每次模型调用一段），以 [MessageAppended] 收尾。 */
    data class TextDelta(override val sessionId: String, val text: String, val speechSafe: Boolean = false) : KbotEvent

    /** 一条消息已经写进仓库（用户、助手或工具结果）。 */
    data class MessageAppended(override val sessionId: String, val message: ChatMessage) : KbotEvent

    data class ToolStarted(override val sessionId: String, val toolUseId: String, val name: String, val summary: String) : KbotEvent
    data class ToolFinished(override val sessionId: String, val toolUseId: String, val name: String, val ok: Boolean, val summary: String) : KbotEvent

    /** 第几步 / 上限，给悬浮进度条用。 */
    data class Progress(override val sessionId: String, val step: Int, val maxSteps: Int, val note: String) : KbotEvent

    data class ConfirmationRequested(val request: ConfirmationRequest) : KbotEvent {
        override val sessionId: String get() = request.sessionId
    }
    data class ConfirmationResolved(override val sessionId: String, val requestId: String, val approved: Boolean) : KbotEvent

    data class DisplayOccupancyChanged(val occupancy: Map<DisplayTarget, DisplayOccupancy>) : KbotEvent {
        override val sessionId: String? get() = null
    }
}

interface EventBus {
    val events: SharedFlow<KbotEvent>
    /** 不挂起；缓冲满时丢最旧的事件（流式文字丢几个片段可以接受，最终以仓库为准）。 */
    fun emit(event: KbotEvent)
}

fun EventBus.forSession(sessionId: String): Flow<KbotEvent> = events.filter { it.sessionId == sessionId }

class FlowEventBus(bufferCapacity: Int = 256) : EventBus {
    private val flow = MutableSharedFlow<KbotEvent>(
        replay = 0,
        extraBufferCapacity = bufferCapacity,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val events: SharedFlow<KbotEvent> = flow.asSharedFlow()
    override fun emit(event: KbotEvent) {
        flow.tryEmit(event)
    }
}
