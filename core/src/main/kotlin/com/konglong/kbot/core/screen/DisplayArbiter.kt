package com.konglong.kbot.core.screen

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** 某块屏的占用情况：谁在用、谁在排队（按先后）。 */
data class DisplayOccupancy(val holder: String?, val queue: List<String>)

/** 占用凭证。release 可重复调用。 */
interface DisplayLease {
    val target: DisplayTarget
    val sessionId: String
    fun release()
}

/**
 * 屏幕仲裁：同一块屏同一时间只允许一个 session 操作，其余按先来后到排队。
 * 同一个 session 对同一块屏重复申请会立刻成功（可重入），但凭证不计数：任何一个 release 都会让出这块屏。
 * 约定由 session 运行时在一轮运行结束时统一 release。
 */
interface DisplayArbiter {
    val occupancy: StateFlow<Map<DisplayTarget, DisplayOccupancy>>
    suspend fun acquire(target: DisplayTarget, sessionId: String): DisplayLease
}

class FifoDisplayArbiter : DisplayArbiter {
    private class Waiter(val sessionId: String, val cont: CancellableContinuation<Unit>)

    private class Slot {
        var holder: String? = null
        val waiters = ArrayDeque<Waiter>()
    }

    private val lock = Any()
    private val slots = mutableMapOf<DisplayTarget, Slot>()
    private val _occupancy = MutableStateFlow<Map<DisplayTarget, DisplayOccupancy>>(emptyMap())
    override val occupancy: StateFlow<Map<DisplayTarget, DisplayOccupancy>> = _occupancy.asStateFlow()

    override suspend fun acquire(target: DisplayTarget, sessionId: String): DisplayLease {
        synchronized(lock) {
            val slot = slots.getOrPut(target) { Slot() }
            if (slot.holder == null || slot.holder == sessionId) {
                slot.holder = sessionId
                publish()
                return Lease(target, sessionId)
            }
        }
        suspendCancellableCoroutine { cont ->
            val waiter = Waiter(sessionId, cont)
            synchronized(lock) {
                val slot = slots.getValue(target)
                if (slot.holder == null) {
                    slot.holder = sessionId
                    publish()
                    cont.resume(Unit)
                    return@suspendCancellableCoroutine
                }
                slot.waiters.addLast(waiter)
                publish()
            }
            cont.invokeOnCancellation {
                synchronized(lock) {
                    val slot = slots[target] ?: return@synchronized
                    if (slot.waiters.remove(waiter)) {
                        publish()
                    } else if (slot.holder == sessionId) {
                        // 已经被交接给我们但协程同时被取消：把屏交给下一个。
                        handOff(target, slot)
                    }
                }
            }
        }
        return Lease(target, sessionId)
    }

    private fun releaseInternal(target: DisplayTarget, sessionId: String) {
        synchronized(lock) {
            val slot = slots[target] ?: return
            if (slot.holder != sessionId) return
            handOff(target, slot)
        }
    }

    /** 调用方持有 lock。 */
    private fun handOff(target: DisplayTarget, slot: Slot) {
        while (true) {
            val next = slot.waiters.removeFirstOrNull()
            if (next == null) {
                slot.holder = null
                slots.remove(target)
                break
            }
            slot.holder = next.sessionId
            if (next.cont.isActive) {
                // 交接后对方若在恢复前被取消，onCancellation 会把屏继续往下交。
                next.cont.resume(Unit) { _, _, _ -> releaseInternal(target, next.sessionId) }
                break
            }
        }
        publish()
    }

    /** 调用方持有 lock。 */
    private fun publish() {
        _occupancy.value = slots.mapValues { (_, s) -> DisplayOccupancy(s.holder, s.waiters.map { it.sessionId }) }
    }

    private inner class Lease(override val target: DisplayTarget, override val sessionId: String) : DisplayLease {
        @Volatile private var released = false
        override fun release() {
            if (released) return
            released = true
            releaseInternal(target, sessionId)
        }
    }
}
