package com.konglong.kbot.nav

import androidx.compose.runtime.mutableStateListOf

/** 应用里的页面。新页面在这里加，由技术负责人维护。 */
sealed interface Route {
    data object Sessions : Route
    data object Live : Route
    data object Bots : Route
    /** botId 为 null 表示新建。 */
    data class BotEdit(val botId: String?) : Route
    data class Chat(val sessionId: String) : Route
    data object Settings : Route
    data object Pairing : Route
    data object DeviceSetup : Route

    // 第二波
    /** 多 session 任务看管面板。 */
    data object Dashboard : Route
    data class BotMemory(val botId: String) : Route
    data object Skills : Route
    /** skillId 为 null 表示新建。 */
    data class SkillEdit(val skillId: String?) : Route
    data object Automations : Route
    /** automationId 为 null 表示新建；新建时可以预先指定 bot。 */
    data class AutomationEdit(val automationId: String?, val botId: String? = null) : Route
    /** 全屏语音对话。 */
    data class Voice(val sessionId: String) : Route

    // 第三波
    /** 电脑端遥控：开关、地址、配对码、已配对的电脑。 */
    data object Remote : Route
}

/** 极简的返回栈导航，不引第三方导航库。 */
class Navigator(start: Route = Route.Sessions) {
    val backStack = mutableStateListOf(start)
    val current: Route get() = backStack.last()

    fun push(route: Route) {
        backStack.add(route)
    }

    /** 返回 false 表示已经在根页面。 */
    fun pop(): Boolean {
        if (backStack.size <= 1) return false
        backStack.removeAt(backStack.lastIndex)
        return true
    }

    fun replaceTop(route: Route) {
        backStack[backStack.lastIndex] = route
    }
}

/** 让返回栈跨过配置变化（旋转屏幕、切深色模式）活下来。 */
class NavViewModel : androidx.lifecycle.ViewModel() {
    val navigator = Navigator()
}
