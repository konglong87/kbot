package com.konglong.kbot.core.realtime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Server-issued tool call plus the exact screen revision the model reasoned about. */
data class RealtimeToolRequest(val id: String, val screenRevision: Long, val name: String, val payload: String)
enum class ToolDispatchStatus { EXECUTED, EXECUTED_SCREEN_CHANGED, DUPLICATE, STALE_SCREEN, CANCELLED, REJECTED }
data class ToolDispatchResult(val status: ToolDispatchStatus, val detail: String = "")
fun interface RealtimeToolExecutor { suspend fun execute(request: RealtimeToolRequest): String }

/** Single-flight, idempotent and revision-guarded bridge. The executor must still revalidate native nodes. */
class ToolDispatchGate(
    private val screenRevision: () -> Long,
    private val executor: RealtimeToolExecutor,
    private val allowedTools: Set<String>,
    private val trace: (String) -> Unit = {},
) {
    private val lock = Mutex()
    private val completed = LinkedHashSet<String>()
    @Volatile private var generation = 0L

    suspend fun dispatch(request: RealtimeToolRequest): ToolDispatchResult = lock.withLock {
        if (request.id.isBlank() || request.name !in allowedTools) return@withLock rejected(request, "not_allowed")
        if (request.id in completed) return@withLock ToolDispatchResult(ToolDispatchStatus.DUPLICATE)
        if (request.screenRevision < 0 || request.screenRevision != screenRevision()) return@withLock rejected(request, "stale_screen")
        val ticket = generation
        completed += request.id // A cancelled or failed call must never be replayed under the same id.
        while (completed.size > COMPLETED_LIMIT) completed.remove(completed.first())
        try {
            val detail = executor.execute(request)
            if (ticket != generation) return@withLock ToolDispatchResult(ToolDispatchStatus.CANCELLED)
            if (request.screenRevision != screenRevision()) {
                trace("tool=screen_changed_after_execution name=${request.name}")
                return@withLock ToolDispatchResult(ToolDispatchStatus.EXECUTED_SCREEN_CHANGED, detail)
            }
            trace("tool=complete name=${request.name}")
            ToolDispatchResult(ToolDispatchStatus.EXECUTED, detail)
        } catch (e: CancellationException) {
            trace("tool=cancelled name=${request.name}")
            throw e
        } catch (e: Exception) {
            trace("tool=failed name=${request.name} type=${e.javaClass.simpleName}")
            ToolDispatchResult(ToolDispatchStatus.REJECTED, "execution_failed")
        }
    }

    /** Invalidates queued reasoning; active coroutine cancellation is owned by the caller's Job. */
    fun interrupt() {
        generation++
        trace("tool=epoch_advanced")
    }

    private fun rejected(request: RealtimeToolRequest, why: String): ToolDispatchResult {
        trace("tool=rejected name=${request.name} reason=$why")
        return ToolDispatchResult(if (why == "stale_screen" || why == "screen_changed") ToolDispatchStatus.STALE_SCREEN else ToolDispatchStatus.REJECTED, why)
    }

    private companion object { const val COMPLETED_LIMIT = 256 }
}
