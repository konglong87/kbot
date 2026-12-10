package com.konglong.kbot.device.bubble

import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.core.session.isActive

/** 球上要显示的汇总。纯逻辑。 */
data class BubbleSummary(val running: Int, val awaiting: Int) {
    val active: Int get() = running + awaiting
    val needsAttention: Boolean get() = awaiting > 0

    /** 球面上的字：有人等确认显示「!」，有任务在跑显示个数（超过 9 显示 9+），空闲不显示数字。 */
    val badge: String
        get() = when {
            awaiting > 0 -> "!"
            running > 9 -> "9+"
            running > 0 -> running.toString()
            else -> ""
        }

    companion object {
        fun of(sessions: List<BubbleSession>) = BubbleSummary(
            running = sessions.count { it.state == SessionState.RUNNING },
            awaiting = sessions.count { it.state == SessionState.AWAITING_CONFIRMATION },
        )
    }
}

enum class DockSide { LEFT, RIGHT }

/** 松手后球贴到哪一边、停在什么高度。纯逻辑，单位都是像素。 */
object EdgeSnap {
    data class Result(val side: DockSide, val x: Int, val y: Int)

    /**
     * [left]、[top] 是球（含说明条时是整个窗口）当前左上角，[width]、[height] 是它的大小；
     * 屏幕可用范围是 0..[screenWidth] × [minY]..[maxY]。
     */
    fun snap(left: Int, top: Int, width: Int, height: Int, screenWidth: Int, minY: Int, maxY: Int): Result {
        val side = if (left + width / 2 < screenWidth / 2) DockSide.LEFT else DockSide.RIGHT
        val x = if (side == DockSide.LEFT) 0 else (screenWidth - width).coerceAtLeast(0)
        val y = top.coerceIn(minY, (maxY - height).coerceAtLeast(minY))
        return Result(side, x, y)
    }
}

/** 底部输入框的发送对象：接着聊某个已有的对话，或者找某个 bot 新开一个。 */
sealed interface BubbleTarget {
    val key: String

    data class Continue(val session: BubbleSession) : BubbleTarget {
        override val key get() = "s:${session.sessionId}"
    }

    data class NewChat(val bot: BubbleBot) : BubbleTarget {
        override val key get() = "b:${bot.botId}"
    }
}

object BubbleTargets {
    /** 最多列几个可以接着聊的对话。 */
    const val MAX_CONTINUE = 3

    /** 可选项：先是能接着聊的（没在跑的）对话，最近的在前，然后是每个 bot 的「新对话」。 */
    fun options(sessions: List<BubbleSession>, bots: List<BubbleBot>): List<BubbleTarget> =
        sessions.filter { !it.state.isActive }.take(MAX_CONTINUE).map { BubbleTarget.Continue(it) } +
            bots.map { BubbleTarget.NewChat(it) }

    /** 用户上次选的还在就用它，否则退回第一个。 */
    fun resolve(options: List<BubbleTarget>, selectedKey: String?): BubbleTarget? =
        options.firstOrNull { it.key == selectedKey } ?: options.firstOrNull()

    /** 点一下换下一个，到头回到第一个。 */
    fun next(options: List<BubbleTarget>, current: BubbleTarget?): BubbleTarget? {
        if (options.isEmpty()) return null
        val i = options.indexOfFirst { it.key == current?.key }
        return options[(i + 1) % options.size]
    }
}
