package com.konglong.kbot.remote.api

import com.konglong.kbot.core.confirm.ConfirmationRequest
import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.core.session.isActive

/** 一个在跑的 session 眼下的进度，来自事件，只存在内存里。 */
data class LiveProgress(
    val step: Int = 0,
    val maxSteps: Int = 0,
    val note: String = "",
    val confirmation: ConfirmationRequest? = null,
)

/**
 * 把事件折成「每个 session 现在做到第几步、在等哪个确认」，给看板接口用。
 * 只在遥控服务开着时运行，所以服务打开之前就在等的确认不会出现在这里。
 */
class LiveState {
    private val lock = Any()
    private val map = HashMap<String, LiveProgress>()

    fun onEvent(e: KbotEvent) = synchronized(lock) {
        when (e) {
            is KbotEvent.StateChanged -> when {
                !e.to.isActive -> map.remove(e.sessionId)
                // 新开一轮：进度归零；确认通过后回到运行：保留
                !e.from.isActive -> map[e.sessionId] = LiveProgress()
                // 确认处理完回到运行：不再等确认，进度保留
                e.to == SessionState.RUNNING -> map[e.sessionId]?.let { map[e.sessionId] = it.copy(confirmation = null) }
                else -> Unit
            }
            is KbotEvent.Progress -> upd(e.sessionId) { it.copy(step = e.step, maxSteps = e.maxSteps, note = e.note.ifBlank { it.note }) }
            is KbotEvent.ToolStarted -> upd(e.sessionId) { it.copy(note = e.summary.ifBlank { it.note }) }
            is KbotEvent.ConfirmationRequested -> upd(e.sessionId) { it.copy(confirmation = e.request) }
            is KbotEvent.ConfirmationResolved -> upd(e.sessionId) { it.copy(confirmation = null) }
            else -> Unit
        }
    }

    fun of(sessionId: String): LiveProgress? = synchronized(lock) { map[sessionId] }

    fun pendingConfirmations(): List<ConfirmationRequest> = synchronized(lock) { map.values.mapNotNull { it.confirmation } }

    private inline fun upd(id: String, f: (LiveProgress) -> LiveProgress) {
        map[id] = f(map[id] ?: LiveProgress())
    }
}
