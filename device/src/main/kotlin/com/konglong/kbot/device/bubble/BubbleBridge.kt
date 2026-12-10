package com.konglong.kbot.device.bubble

import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.session.SessionState
import kotlinx.coroutines.flow.Flow

/** 悬浮球里展示的一条 session 摘要。 */
data class BubbleSession(
    val sessionId: String,
    val botName: String,
    val avatar: Avatar,
    val title: String,
    val state: SessionState,
    /** 当前在做什么 / 最近一句话。 */
    val note: String,
    /** 等你确认时的请求 id 和说明。 */
    val pendingConfirmationId: String? = null,
    val pendingConfirmation: String? = null,
    /** 在用户眼前的主屏上干活（后台虚拟屏上的任务不会点到悬浮窗）。 */
    val usesMainScreen: Boolean = true,
)

/** 悬浮球里可以直接开聊的 bot。 */
data class BubbleBot(val botId: String, val name: String, val avatar: Avatar)

/** 悬浮球和应用其余部分之间的桥，由 :app 实现并赋给 [com.konglong.kbot.device.DeviceModule.bubbleBridge]。 */
interface BubbleBridge {
    /** 最近活跃的 session（运行中、等你确认的排前面）。 */
    val activeSessions: Flow<List<BubbleSession>>
    val availableBots: Flow<List<BubbleBot>>
    suspend fun send(sessionId: String, text: String): Boolean
    /** 新建一个 session 并发出第一句，返回 session id。 */
    suspend fun startNew(botId: String, text: String): String?
    fun stop(sessionId: String)
    fun resolveConfirmation(requestId: String, approved: Boolean)
    /** 打开 kbot 并跳到这个 session 的聊天页。 */
    fun openInApp(sessionId: String)
}
