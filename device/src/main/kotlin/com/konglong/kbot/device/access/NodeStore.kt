package com.konglong.kbot.device.access

import android.view.accessibility.AccessibilityNodeInfo
import com.konglong.kbot.core.screen.ScreenSnapshot
import java.util.concurrent.ConcurrentHashMap

/**
 * 每块屏最近一次读屏的结果：快照，加上 id → 真实节点的映射，供按 id 操作。
 * 再读一次就整体换掉，旧 id 随之失效。
 */
internal class NodeStore {
    class Held(val snapshot: ScreenSnapshot, val live: Map<Int, AccessibilityNodeInfo>)

    private val held = ConcurrentHashMap<Int, Held>()

    fun put(displayId: Int, h: Held) {
        held[displayId] = h
    }

    fun get(displayId: Int): Held? = held[displayId]
}
