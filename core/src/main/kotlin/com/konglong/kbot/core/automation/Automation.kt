package com.konglong.kbot.core.automation

import com.konglong.kbot.core.session.DisplayMode
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** 什么时候主动干活。时间都按手机本地时区算。 */
@Serializable
sealed interface Trigger {
    /** 某个时刻一次。 */
    @Serializable @SerialName("at")
    data class At(val epochMillis: Long) : Trigger

    /** 每天几点几分。 */
    @Serializable @SerialName("daily")
    data class Daily(val hour: Int, val minute: Int) : Trigger

    /** 每周哪几天几点几分，[daysOfWeek] 用 1=周一 … 7=周日。 */
    @Serializable @SerialName("weekly")
    data class Weekly(val daysOfWeek: Set<Int>, val hour: Int, val minute: Int) : Trigger

    /** 每隔多少分钟（不小于 15）。 */
    @Serializable @SerialName("interval")
    data class Interval(val minutes: Int) : Trigger

    /** 收到通知时：[packageName] 为空表示任意应用，[keyword] 为空表示不看内容。 */
    @Serializable @SerialName("notification")
    data class OnNotification(val packageName: String? = null, val keyword: String? = null) : Trigger

    /** 某个 session（为空表示这个 bot 的任意 session）跑完一轮之后接着做。 */
    @Serializable @SerialName("session_finished")
    data class OnSessionFinished(val sessionId: String? = null) : Trigger
}

/**
 * 一条自动任务：到点（或条件满足）时，让 [botId] 带着 [prompt] 跑一轮，跑完主动通知用户。
 * [sessionId] 为空时每次新建一个 session；不为空时都发到同一个 session 里。
 */
@Serializable
data class Automation(
    val id: String,
    val botId: String,
    val title: String,
    val prompt: String,
    val trigger: Trigger,
    val sessionId: String? = null,
    val displayMode: DisplayMode = DisplayMode.VIRTUAL,
    val enabled: Boolean = true,
    val lastRunAtMillis: Long? = null,
    val nextRunAtMillis: Long? = null,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
)

/** 由 :data 实现。 */
interface AutomationRepository {
    fun observeAll(): Flow<List<Automation>>
    fun observeByBot(botId: String): Flow<List<Automation>>
    suspend fun get(id: String): Automation?
    suspend fun listEnabled(): List<Automation>
    suspend fun upsert(automation: Automation)
    suspend fun delete(id: String)
}

/** 把自动任务交给系统闹钟/通知监听去触发。由 :automation 实现。 */
interface AutomationScheduler {
    /** 新建、修改、启停之后调用，按 [Automation.trigger] 重新排期，并返回算出的下次时间。 */
    suspend fun reschedule(automation: Automation): Long?
    suspend fun cancel(automationId: String)
}
