package com.konglong.kbot.device.overlay

import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.core.session.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 悬浮条和通知要显示的一个运行中的 session。 */
data class SessionStatus(
    val sessionId: String,
    /** 一般是 bot 名；还没查到时为 null。 */
    val label: String?,
    val step: Int,
    val maxSteps: Int,
    val note: String,
    val awaitingConfirmation: Boolean,
    val queued: Boolean,
)

/** 把事件流折成「现在有哪些 session 在跑、各自在做什么」。纯逻辑，不碰 Android。 */
class SessionStatusTracker(private val onNewSession: (sessionId: String) -> Unit = {}) {
    private class Entry(var label: String? = null, var step: Int = 0, var maxSteps: Int = 0, var note: String = "", var awaiting: Boolean = false)

    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>()
    private var queued: Set<String> = emptySet()
    private val _statuses = MutableStateFlow<List<SessionStatus>>(emptyList())
    val statuses: StateFlow<List<SessionStatus>> = _statuses.asStateFlow()

    fun onEvent(event: KbotEvent) {
        var created: String? = null
        synchronized(lock) {
            when (event) {
                is KbotEvent.StateChanged -> {
                    if (event.to.isActive) {
                        val e = entries.getOrPut(event.sessionId) { Entry().also { created = event.sessionId } }
                        e.awaiting = event.to == SessionState.AWAITING_CONFIRMATION
                    } else {
                        entries.remove(event.sessionId)
                    }
                }
                is KbotEvent.Progress -> entries[event.sessionId]?.let {
                    it.step = event.step
                    it.maxSteps = event.maxSteps
                    if (event.note.isNotBlank()) it.note = event.note
                }
                is KbotEvent.ToolStarted -> entries[event.sessionId]?.let { if (event.summary.isNotBlank()) it.note = event.summary }
                is KbotEvent.ConfirmationRequested -> entries[event.sessionId]?.awaiting = true
                is KbotEvent.ConfirmationResolved -> entries[event.sessionId]?.awaiting = false
                is KbotEvent.DisplayOccupancyChanged -> queued = event.occupancy.values.flatMap { it.queue }.toSet()
                else -> return
            }
            publish()
        }
        created?.let(onNewSession)
    }

    fun setLabel(sessionId: String, label: String) {
        synchronized(lock) {
            val e = entries[sessionId] ?: return
            e.label = label
            publish()
        }
    }

    private fun publish() {
        _statuses.value = entries.map { (id, e) ->
            SessionStatus(id, e.label, e.step, e.maxSteps, e.note, e.awaiting, id in queued)
        }
    }
}
