package com.konglong.kbot.ui.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.konglong.kbot.core.confirm.ConfirmationDecision
import com.konglong.kbot.core.repo.BotRepository
import com.konglong.kbot.core.repo.SessionQuery
import com.konglong.kbot.core.repo.SessionRepository
import com.konglong.kbot.core.screen.DisplayOccupancy
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.Screenshot
import com.konglong.kbot.core.session.SessionRuntime
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn

/** 看板页的逻辑：把仓库、实时进度、屏幕占用合成一份 [BoardState]，并转发停止和确认操作。 */
class DashboardViewModel(
    sessions: SessionRepository,
    bots: BotRepository,
    private val tracker: LiveSessionTracker,
    occupancy: StateFlow<Map<DisplayTarget, DisplayOccupancy>>,
    private val runtime: SessionRuntime,
    capture: suspend (displayId: Int) -> Screenshot?,
    private val clock: () -> Long = System::currentTimeMillis,
    tickMillis: Long = 30_000,
) : ViewModel() {
    private val thumbnails = ThumbnailRefresher(capture)

    /** 虚拟屏缩略图，key 是 session id。 */
    val shots: StateFlow<Map<String, Screenshot>> = thumbnails.shots

    private val tick: Flow<Long> = flow {
        while (true) {
            emit(clock())
            delay(tickMillis)
        }
    }

    /** null 表示还在加载，界面别急着显示「空」。 */
    val state: StateFlow<BoardState?> = combine(
        sessions.observe(SessionQuery()),
        bots.observeAll(),
        tracker.live,
        occupancy,
        tick,
    ) { s, b, live, occ, now ->
        BoardModel.build(s, b, live, occ, runtime::displayOf, now)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** 页面可见期间一直挂着，页面不可见时由调用方取消。 */
    suspend fun runThumbnails(): Nothing = thumbnails.run { state.value?.thumbnailTargets.orEmpty() }

    fun stop(sessionId: String) = runtime.stop(sessionId)

    fun resolve(sessionId: String, approved: Boolean) {
        val request = tracker.live.value[sessionId]?.confirmation ?: return
        runtime.resolveConfirmation(request.id, if (approved) ConfirmationDecision.APPROVED else ConfirmationDecision.DENIED)
    }
}
