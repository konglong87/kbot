package com.konglong.kbot.core.tools.phone

import com.konglong.kbot.core.screen.ScreenAction
import com.konglong.kbot.core.screen.ScreenSnapshot
import com.konglong.kbot.core.screen.UiNode

/** 判断动作要碰的那个控件，在两次读屏之间有没有变。只看目标本身，屏幕别处的时钟、动画不算。 */
object TargetCheck {
    fun sameControl(a: UiNode, b: UiNode) =
        a.bounds == b.bounds && a.text == b.text && a.contentDescription == b.contentDescription && a.className == b.className

    fun changed(action: ScreenAction, was: ScreenSnapshot, now: ScreenSnapshot): Boolean {
        if (was.packageName != now.packageName || was.width != now.width || was.height != now.height) return true
        return when (action) {
            is ScreenAction.TapNode -> differs(NodeLabels.byId(was, action.nodeId), NodeLabels.byId(now, action.nodeId))
            is ScreenAction.Tap -> differs(at(was, action.x, action.y), at(now, action.x, action.y))
            is ScreenAction.LongPress -> differs(at(was, action.x, action.y), at(now, action.x, action.y))
            is ScreenAction.Swipe -> differs(at(was, action.fromX, action.fromY), at(now, action.fromX, action.fromY))
            is ScreenAction.InputText ->
                if (action.nodeId != null) differs(NodeLabels.byId(was, action.nodeId), NodeLabels.byId(now, action.nodeId))
                else differs(focusedInput(was), focusedInput(now))
            is ScreenAction.Scroll -> action.nodeId != null && differs(NodeLabels.byId(was, action.nodeId), NodeLabels.byId(now, action.nodeId))
            ScreenAction.Back, ScreenAction.Home, is ScreenAction.LaunchApp -> false
        }
    }

    private fun differs(a: UiNode?, b: UiNode?) = if (a == null || b == null) a !== b else !sameControl(a, b)

    private fun focusedInput(s: ScreenSnapshot) = s.nodes.firstOrNull { it.editable && it.focused }

    /** 坐标落在的最小控件。 */
    private fun at(s: ScreenSnapshot, x: Int, y: Int): UiNode? = s.nodes
        .filter { val b = it.bounds; x >= b.left && x < b.right && y >= b.top && y < b.bottom }
        .minByOrNull { it.bounds.width.toLong() * it.bounds.height }
}
