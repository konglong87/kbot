package com.konglong.kbot.core.live

import kotlinx.coroutines.flow.StateFlow

/** 本地与未来远端共用的最小会话契约。所有调用都在会话所有者线程串行进行。
 * 识别开始或收到新命令时取票，只有最新的最终结果能消费一次。部分字幕没有执行权限。
 */
interface RealtimeSession {
    val state: StateFlow<LiveState>
    fun beginInput(): Long
    fun submit(ticket: Long, intent: LiveIntent): Boolean
    fun interrupt()
    fun close()
}

class LocalRealtimeSession(private val coordinator: LiveCoordinator) : RealtimeSession {
    override val state = coordinator.state
    private var sequence = 0L
    private var pending: Long? = null
    private var closed = false

    override fun beginInput(): Long {
        check(!closed) { "Session closed" }
        return (++sequence).also { pending = it }
    }

    override fun submit(ticket: Long, intent: LiveIntent): Boolean {
        if (closed || pending != ticket) return false
        pending = null
        coordinator.accept(intent)
        return true
    }

    override fun interrupt() {
        if (closed) return
        pending = null
        coordinator.stop()
    }

    override fun close() {
        interrupt()
        closed = true
    }
}
