package com.konglong.kbot.device.access

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ConcurrentHashMap

/** 每块屏各自的界面变化计数。用户在主屏上滑动，不能让后台虚拟屏上的任务以为自己的动作生效了。 */
internal class DisplayChanges(private val ownPackage: String) {
    private val counts = ConcurrentHashMap<Int, MutableStateFlow<Long>>()

    fun of(displayId: Int): StateFlow<Long> = counts.getOrPut(displayId) { MutableStateFlow(0L) }

    /** [displayId] 为 null 表示系统没说是哪块屏，只能当成主屏的。 */
    fun record(displayId: Int?, pkg: String?) {
        // kbot 自己的悬浮条每一步都在更新，状态栏的时钟和图标也一直在变，都不是动作的结果
        if (pkg == ownPackage || pkg == SYSTEM_UI) return
        val id = displayId?.takeIf { it >= 0 } ?: MAIN
        counts.getOrPut(id) { MutableStateFlow(0L) }.let { flow -> synchronized(flow) { flow.value++ } }
    }

    private companion object {
        const val MAIN = 0
        const val SYSTEM_UI = "com.android.systemui"
    }
}
