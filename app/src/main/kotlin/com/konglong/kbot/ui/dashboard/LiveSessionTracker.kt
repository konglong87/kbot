package com.konglong.kbot.ui.dashboard

import com.konglong.kbot.core.confirm.ConfirmationRequest
import com.konglong.kbot.core.event.EventBus
import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.screen.DisplayOccupancy
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.core.session.isActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 一个正在跑的 session 眼下的实时信息，只存在于内存里，来自事件。 */
data class LiveInfo(
    val step: Int = 0,
    val maxSteps: Int = 0,
    /** 正在做的事：最近一次工具调用的说明，或进度里带的备注。 */
    val note: String = "",
    /** 等你确认的那一条请求，同意/拒绝要用它的 id。 */
    val confirmation: ConfirmationRequest? = null,
)

/**
 * 把事件流折成「每个在跑的 session 现在做到哪一步」。
 * 看板和悬浮球共用同一份，所以放在应用级一直开着：页面没打开时发生的确认请求也不会漏。
 * 纯逻辑，不碰 Android；[onEvent] 可以在任意线程调用。
 */
class LiveSessionTracker {
    private val lock = Any()
    private val entries = HashMap<String, LiveInfo>()
    private val _live = MutableStateFlow<Map<String, LiveInfo>>(emptyMap())

    /** 只含运行中或等确认的 session。 */
    val live: StateFlow<Map<String, LiveInfo>> = _live.asStateFlow()

    fun attach(scope: CoroutineScope, events: EventBus): Job = scope.launch { events.events.collect(::onEvent) }

    fun onEvent(event: KbotEvent) {
        synchronized(lock) {
            when (event) {
                is KbotEvent.StateChanged -> if (event.to.isActive) {
                    // 从非运行态进入运行态是新的一轮，进度清零；等确认回到运行不清
                    val base = if (event.from.isActive) entries[event.sessionId] ?: LiveInfo() else LiveInfo()
                    entries[event.sessionId] = if (event.to == SessionState.AWAITING_CONFIRMATION) base else base.copy(confirmation = null)
                } else {
                    entries.remove(event.sessionId)
                }
                is KbotEvent.Progress -> update(event.sessionId) {
                    it.copy(step = event.step, maxSteps = event.maxSteps, note = event.note.ifBlank { it.note })
                }
                is KbotEvent.ToolStarted -> update(event.sessionId) { it.copy(note = event.summary.ifBlank { it.note }) }
                is KbotEvent.ConfirmationRequested -> update(event.sessionId) { it.copy(confirmation = event.request) }
                is KbotEvent.ConfirmationResolved -> update(event.sessionId) { it.copy(confirmation = null) }
                else -> return
            }
            _live.value = HashMap(entries)
        }
    }

    private inline fun update(sessionId: String, change: (LiveInfo) -> LiveInfo) {
        // 漏了开始事件也能补上条目；界面总是拿仓库里的状态过滤，不会因此多显示已结束的 session
        entries[sessionId] = change(entries[sessionId] ?: LiveInfo())
    }

    companion object {
        /** 该 session 在某块屏上排第几位：0 是第一个等着的；不在排队返回 null。 */
        fun queuePosition(occupancy: Map<DisplayTarget, DisplayOccupancy>, sessionId: String): Int? {
            for (o in occupancy.values) {
                val i = o.queue.indexOf(sessionId)
                if (i >= 0) return i
            }
            return null
        }
    }
}
