package com.konglong.kbot.ui.dashboard

import com.konglong.kbot.core.screen.Screenshot
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.coroutines.cancellation.CancellationException

/**
 * 给虚拟屏上的 session 定时抓小缩略图。节流靠两条：一轮里一块屏接一块屏地抓（不并发），
 * 两轮之间隔 [intervalMillis]；只有在 [run] 被调用期间才抓，页面不可见时调用方把它取消即可。
 */
class ThumbnailRefresher(
    private val capture: suspend (displayId: Int) -> Screenshot?,
    private val intervalMillis: Long = DEFAULT_INTERVAL_MILLIS,
) {
    private val _shots = MutableStateFlow<Map<String, Screenshot>>(emptyMap())
    val shots: StateFlow<Map<String, Screenshot>> = _shots.asStateFlow()

    /** 抓一轮。某块屏抓不到（屏刚建、被释放）就保留上一张，不影响别的屏。 */
    suspend fun refreshOnce(targets: List<Pair<String, Int>>) {
        val wanted = targets.map { it.first }.toSet()
        _shots.update { old -> old.filterKeys { it in wanted } }
        for ((sessionId, displayId) in targets) {
            val shot = try {
                capture(displayId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (shot != null) _shots.update { it + (sessionId to shot) }
        }
    }

    suspend fun run(targets: () -> List<Pair<String, Int>>): Nothing {
        while (true) {
            refreshOnce(targets())
            delay(intervalMillis)
        }
    }

    companion object {
        const val DEFAULT_INTERVAL_MILLIS = 4_000L
    }
}
