package com.konglong.kbot.core.realtime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Server-issued tool call. */
data class RealtimeToolRequest(val id: String, val name: String, val payload: String)
enum class ToolDispatchStatus { EXECUTED, DUPLICATE, CANCELLED, REJECTED }
data class ToolDispatchResult(val status: ToolDispatchStatus, val detail: String = "")
fun interface RealtimeToolExecutor { suspend fun execute(request: RealtimeToolRequest): String }

/**
 * Single-flight, idempotent bridge. It never judges whether the page is still current: the executor compares the
 * control the model saw with the live one, so unrelated clock ticks or animations cannot block every tool.
 */
class ToolDispatchGate(
    private val executor: RealtimeToolExecutor,
    private val allowedTools: Set<String>,
    private val trace: (String) -> Unit = {},
) {
    private val lock = Mutex()
    private val completed = LinkedHashSet<String>()
    @Volatile private var generation = 0L

    suspend fun dispatch(request: RealtimeToolRequest): ToolDispatchResult = lock.withLock {
        if (request.id.isBlank() || request.name !in allowedTools) {
            trace("tool=rejected name=${request.name} reason=not_allowed")
            return@withLock ToolDispatchResult(ToolDispatchStatus.REJECTED, "not_allowed")
        }
        if (request.id in completed) return@withLock ToolDispatchResult(ToolDispatchStatus.DUPLICATE)
        val ticket = generation
        completed += request.id // A cancelled or failed call must never be replayed under the same id.
        while (completed.size > COMPLETED_LIMIT) completed.remove(completed.first())
        try {
            val detail = executor.execute(request)
            if (ticket != generation) return@withLock ToolDispatchResult(ToolDispatchStatus.CANCELLED)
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

    private companion object { const val COMPLETED_LIMIT = 256 }
}
