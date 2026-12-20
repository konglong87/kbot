package com.konglong.kbot.core.live

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withTimeoutOrNull

/** 仅保留递增的失效信号，不缓存界面文字或跨快照的节点 ID。信号只唤醒读取，不能证明成功。 */
class ScreenContextEngine(
    private val changes: StateFlow<Long>,
    private val trace: (String) -> Unit = {},
) {
    val revision: Long get() = changes.value

    /** 只交付稳定版本的投影；事件风暴只保留最新信号，读不到时丢弃旧目标。 */
    suspend fun <T : Any> follow(
        read: suspend () -> T?,
        update: (revision: Long, value: T?) -> Unit,
    ) {
        changes.collectLatest { version ->
            delay(FOLLOW_SETTLE_MS)
            val value = try {
                withTimeoutOrNull(FOLLOW_READ_MS) { read() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                trace("screen=unavailable type=${e.javaClass.simpleName}")
                null
            }
            currentCoroutineContext().ensureActive()
            if (version == revision) update(version, value)
        }
    }

    /** 在派发之前记下 revision，避免点击同步触发的事件落在订阅之前。只重试读取，绝不重发操作。 */
    suspend fun <T : Any> awaitVerified(
        before: Long,
        read: suspend () -> T,
        matches: (T) -> Boolean,
    ): T? = withTimeoutOrNull(VERIFY_TIMEOUT_MS) {
        var seen = before
        var candidate = false
        repeat(MAX_READS) { attempt ->
            val wake = if (candidate) {
                delay(CONFIRM_MS)
                "confirm"
            } else {
                val changed = withTimeoutOrNull(FALLBACK_MS) { changes.first { it != seen } }
                if (changed != null) {
                    delay(COALESCE_MS)
                    "event"
                } else "fallback"
            }
            seen = revision
            val sample = try {
                read()
            } catch (e: CancellationException) {
                throw e
            } catch (_: IllegalStateException) {
                // 主题切换时窗口短暂消失，读取器拒绝非目标窗口。
                null
            }
            currentCoroutineContext().ensureActive()
            val hit = sample != null && matches(sample)
            trace("verify=$wake sample=${attempt + 1} match=$hit")
            if (candidate && hit) return@withTimeoutOrNull sample
            candidate = hit
        }
        null
    }

    private companion object {
        const val FOLLOW_SETTLE_MS = 100L
        const val FOLLOW_READ_MS = 750L
        const val VERIFY_TIMEOUT_MS = 2_500L
        const val FALLBACK_MS = 240L
        const val COALESCE_MS = 48L
        const val CONFIRM_MS = 120L
        const val MAX_READS = 12
    }
}
