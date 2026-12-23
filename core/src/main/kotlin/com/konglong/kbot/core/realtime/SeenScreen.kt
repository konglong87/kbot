package com.konglong.kbot.core.realtime

import com.konglong.kbot.core.screen.ScreenSnapshot

/**
 * 这通电话里，模型最近一次真正看到的是哪一屏。
 * 屏幕摘要先登记（[offer]），等传输层确认发给了模型（[delivered]）才算看到；工具结果里带的屏幕用 [saw] 记下。
 * 换连接后模型的上下文没了，要 [reset]。
 */
class SeenScreen {
    private val offered = LinkedHashMap<Long, ScreenSnapshot>()

    @Volatile var current: ScreenSnapshot? = null
        private set

    @Synchronized fun offer(revision: Long, snapshot: ScreenSnapshot) {
        offered[revision] = snapshot
        while (offered.size > MAX_OFFERED) offered.remove(offered.keys.first())
    }

    @Synchronized fun delivered(revision: Long) { offered[revision]?.let { current = it } }
    @Synchronized fun saw(snapshot: ScreenSnapshot) { current = snapshot }
    @Synchronized fun reset() { offered.clear(); current = null }

    private companion object { const val MAX_OFFERED = 4 }
}
