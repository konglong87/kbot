package com.konglong.kbot.core.tools.phone

import com.konglong.kbot.core.screen.ScreenSnapshot
import com.konglong.kbot.core.screen.UiNode

/** 在快照里按 id、坐标找控件，以及取控件上给人看的文字。 */
internal object NodeLabels {
    fun byId(snapshot: ScreenSnapshot?, id: Int): UiNode? = snapshot?.nodes?.firstOrNull { it.id == id }

    /** 包含该点的最小控件，再向上找最近的可点击祖先。 */
    fun hitTarget(snapshot: ScreenSnapshot?, x: Int, y: Int): UiNode? {
        val nodes = snapshot?.nodes ?: return null
        val hit = nodes.filter { x >= it.bounds.left && x < it.bounds.right && y >= it.bounds.top && y < it.bounds.bottom }
            .minByOrNull { it.bounds.width.toLong() * it.bounds.height } ?: return null
        val byId = nodes.associateBy { it.id }
        var cur: UiNode? = hit
        var guard = 0
        while (cur != null && guard++ < 20) {
            if (cur.clickable || cur.longClickable) return cur
            cur = cur.parentId?.let { byId[it] }
        }
        return hit
    }

    /** 控件自己和不可交互的后代上的文字、描述，逐条列出。 */
    fun labelsOf(snapshot: ScreenSnapshot?, node: UiNode): List<String> {
        val nodes = snapshot?.nodes ?: return own(node)
        val children = nodes.groupBy { it.parentId }
        val out = ArrayList<String>(own(node))
        fun walk(p: Int) {
            for (c in children[p].orEmpty()) {
                if (c.clickable || c.editable || c.checkable) continue
                out += own(c)
                walk(c.id)
            }
        }
        walk(node.id)
        return out
    }

    /** 给人看的一个简短名字，用在工具结果里。 */
    fun shortName(snapshot: ScreenSnapshot?, node: UiNode): String {
        val l = labelsOf(snapshot, node).firstOrNull()
        return if (l != null) "#${node.id}「${l.take(20)}」" else "#${node.id}"
    }

    private fun own(n: UiNode): List<String> =
        listOfNotNull(n.text, n.contentDescription).map { it.trim() }.filter { it.isNotEmpty() }
}
