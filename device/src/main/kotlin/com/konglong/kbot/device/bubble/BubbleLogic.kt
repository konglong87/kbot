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
     * 屏幕可用范围是 0..[screenWidth] × [minY]..[maxY]。[gap] 是球和屏幕左右边缘之间留的缝：
     * 全面屏手势导航的「返回」手势区就在最边上，球紧贴边缘时从球上横着拖会被系统当成返回手势抢走。
     */
    fun snap(left: Int, top: Int, width: Int, height: Int, screenWidth: Int, minY: Int, maxY: Int, gap: Int = 0): Result {
        val side = if (left + width / 2 < screenWidth / 2) DockSide.LEFT else DockSide.RIGHT
        val x = if (side == DockSide.LEFT) gap else (screenWidth - width - gap).coerceAtLeast(0)
        val y = top.coerceIn(minY, (maxY - height).coerceAtLeast(minY))
        return Result(side, x, y)
    }

    /** 拖动过程中把球限制在屏幕可用范围内，返回球左上角。 */
    fun clamp(left: Int, top: Int, width: Int, height: Int, screenWidth: Int, minY: Int, maxY: Int): BallPoint =
        BallPoint(
            left.coerceIn(0, (screenWidth - width).coerceAtLeast(0)),
            top.coerceIn(minY, (maxY - height).coerceAtLeast(minY)),
        )
}

data class BallPoint(val x: Int, val y: Int)

/**
 * 手指拖球的状态机：区分「点一下」和「拖」。纯逻辑，坐标都是屏幕像素（rawX/rawY）。
 * 球的位置 = 按下时球的位置 + 手指移动的距离，不依赖窗口当时有没有重新布局过。
 */
class BallDrag(private val slop: Int) {
    enum class End { TAP, DROP, NONE }

    private var tracking = false
    private var downX = 0f
    private var downY = 0f
    private var originX = 0
    private var originY = 0

    var dragging = false
        private set

    /** 拖动中球应在的位置（左上角）；没开始拖时是按下时的位置。 */
    var position = BallPoint(0, 0)
        private set

    fun down(rawX: Float, rawY: Float, ballX: Int, ballY: Int) {
        tracking = true
        dragging = false
        downX = rawX
        downY = rawY
        originX = ballX
        originY = ballY
        position = BallPoint(ballX, ballY)
    }

    /** 手指移动。第一次超过 [slop] 才算拖；返回 true 表示这次移动让球换了位置。 */
    fun move(rawX: Float, rawY: Float): Boolean {
        if (!tracking) return false
        val dx = rawX - downX
        val dy = rawY - downY
        if (!dragging) {
            if (dx * dx + dy * dy <= slop.toLong() * slop) return false
            dragging = true
        }
        val next = BallPoint(originX + dx.toInt(), originY + dy.toInt())
        if (next == position) return false
        position = next
        return true
    }

    fun up(): End = finish(isUp = true)

    /** 系统取消了这次触摸（比如被返回手势抢走）：拖到一半就按已拖到的位置收尾，没拖就什么都不做。 */
    fun cancel(): End = finish(isUp = false)

    private fun finish(isUp: Boolean): End {
        if (!tracking) return End.NONE
        tracking = false
        val wasDragging = dragging
        dragging = false
        return when {
            wasDragging -> End.DROP
            isUp -> End.TAP
            else -> End.NONE
        }
    }
}

/** 展开的面板怎么摆，才不挡住智能体要操作的屏幕。纯逻辑。 */
object PanelPolicy {
    /** 有任务正在自己动手（不是等确认）：它可能正在点主屏，面板盖在上面就会被点到。 */
    /** 有主屏任务在动手时，面板要给操作区让位；后台虚拟屏上的任务不算。 */
    fun busy(sessions: List<BubbleSession>): Boolean = sessions.any { it.state == SessionState.RUNNING && it.usesMainScreen }

    /**
     * 面板展开着，任务刚开始动手（或者用户刚从面板发出了一句话）就自动收成球，把整屏让出来。
     * 用户正在打字时不打断，除非他刚按了发送。
     */
    fun shouldAutoCollapse(wasBusy: Boolean, busy: Boolean, expanded: Boolean, typing: Boolean, justSent: Boolean): Boolean =
        expanded && busy && (justSent || (!wasBusy && !typing))

    /** 有任务动手时，用户手动展开的面板贴到顶部（底部的标签栏、导航栏最常被点），列表也压矮。 */
    fun atTop(busy: Boolean): Boolean = busy

    /** 列表区最高多少像素：平时不超过屏高的 40%，任务在动手时不超过 20%。 */
    fun listMaxHeight(screenHeight: Int, busy: Boolean): Int = (screenHeight * if (busy) 0.2f else 0.4f).toInt()

    /** 悬浮窗占的屏幕矩形（左上右下）。展开的面板在底部居中或顶部居中；[offsetY] 是离那条边的距离。 */
    fun expandedRect(screenWidth: Int, screenHeight: Int, width: Int, height: Int, offsetY: Int, atTop: Boolean, topInset: Int): IntArray {
        val left = (screenWidth - width) / 2
        val top = if (atTop) topInset + offsetY else screenHeight - offsetY - height
        return intArrayOf(left, top, left + width, top + height)
    }

    /** 手势要点的位置落在悬浮窗里吗。 */
    fun covers(rect: IntArray, x: Int, y: Int): Boolean = x >= rect[0] && x < rect[2] && y >= rect[1] && y < rect[3]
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
