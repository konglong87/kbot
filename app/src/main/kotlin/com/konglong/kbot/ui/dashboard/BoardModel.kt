package com.konglong.kbot.ui.dashboard

import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.screen.DisplayOccupancy
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.session.DisplayMode
import com.konglong.kbot.core.session.Session
import com.konglong.kbot.core.session.SessionState

/** 卡片上显示的屏：主屏，或后台虚拟屏（虚拟屏还没建好时 id 为 null）。 */
sealed interface CardScreen {
    data object Main : CardScreen
    data class Virtual(val displayId: Int?) : CardScreen
}

data class BoardCard(
    val session: Session,
    val bot: BotConfig?,
    /** 运行中或等确认时才有。 */
    val live: LiveInfo?,
    val screen: CardScreen,
    /** 在主屏上排第几位（0 起）；不在排队为 null。 */
    val queuePosition: Int?,
    /** 此刻正占着主屏。 */
    val holdsMain: Boolean,
)

/** 一屏要显示的内容：等你确认的、在跑的、刚结束的，外加主屏的占用情况。 */
data class BoardState(
    val awaiting: List<BoardCard>,
    val running: List<BoardCard>,
    val recent: List<BoardCard>,
    val mainHolder: BoardCard?,
    val mainQueue: List<BoardCard>,
) {
    val activeCount: Int get() = awaiting.size + running.size
    val isEmpty: Boolean get() = awaiting.isEmpty() && running.isEmpty() && recent.isEmpty()

    /** 需要刷缩略图的虚拟屏：session id 配 displayId。 */
    val thumbnailTargets: List<Pair<String, Int>>
        get() = (awaiting + running).mapNotNull { c ->
            (c.screen as? CardScreen.Virtual)?.displayId?.let { c.session.id to it }
        }

    companion object {
        val Empty = BoardState(emptyList(), emptyList(), emptyList(), null, emptyList())
    }
}

object BoardModel {
    /** 结束多久之内算「刚结束」。 */
    const val RECENT_MILLIS = 30 * 60 * 1000L
    const val MAX_RECENT = 8

    fun build(
        sessions: List<Session>,
        bots: List<BotConfig>,
        live: Map<String, LiveInfo>,
        occupancy: Map<DisplayTarget, DisplayOccupancy>,
        displayOf: (sessionId: String) -> DisplayTarget?,
        nowMillis: Long,
    ): BoardState {
        val botById = bots.associateBy { it.id }
        val mainSlot = occupancy[DisplayTarget.Main]

        fun card(s: Session): BoardCard {
            val active = s.state == SessionState.RUNNING || s.state == SessionState.AWAITING_CONFIRMATION
            val screen = when (val t = displayOf(s.id)) {
                is DisplayTarget.Virtual -> CardScreen.Virtual(t.displayId)
                DisplayTarget.Main -> CardScreen.Main
                null -> if (s.displayMode == DisplayMode.VIRTUAL) CardScreen.Virtual(null) else CardScreen.Main
            }
            val position = if (active) LiveSessionTracker.queuePosition(occupancy, s.id) else null
            return BoardCard(
                session = s,
                bot = botById[s.botId],
                live = if (active) live[s.id] ?: LiveInfo() else null,
                screen = screen,
                queuePosition = position,
                holdsMain = active && mainSlot?.holder == s.id,
            )
        }

        val visible = sessions.filter { !it.archived }
        val awaiting = visible.filter { it.state == SessionState.AWAITING_CONFIRMATION }
            .sortedBy { it.updatedAtMillis } // 等得最久的排最前
            .map(::card)
        val running = visible.filter { it.state == SessionState.RUNNING }
            .sortedByDescending { it.createdAtMillis } // 按创建时间排，卡片不会因为刚有新消息就跳位置
            .map(::card)
        val recent = visible
            .filter { (it.state == SessionState.COMPLETED || it.state == SessionState.FAILED) && nowMillis - it.updatedAtMillis <= RECENT_MILLIS }
            .sortedByDescending { it.updatedAtMillis }
            .take(MAX_RECENT)
            .map(::card)

        val byId = (awaiting + running).associateBy { it.session.id }
        return BoardState(
            awaiting = awaiting,
            running = running,
            recent = recent,
            mainHolder = mainSlot?.holder?.let(byId::get),
            mainQueue = mainSlot?.queue.orEmpty().mapNotNull(byId::get),
        )
    }
}
