package com.konglong.kbot.core.repo

import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.session.Session
import com.konglong.kbot.core.session.SessionState
import kotlinx.coroutines.flow.Flow

/** 仓库接口由 :data 用 Room 实现。所有挂起函数都可以在任意线程调用。 */
interface BotRepository {
    fun observeAll(): Flow<List<BotConfig>>
    fun observe(id: String): Flow<BotConfig?>
    suspend fun get(id: String): BotConfig?
    suspend fun upsert(bot: BotConfig)
    suspend fun delete(id: String)
}

data class SessionQuery(
    val botId: String? = null,
    val includeArchived: Boolean = false,
    /** 按标题和最近消息摘要模糊搜索；为空不过滤。 */
    val search: String = "",
)

interface SessionRepository {
    /** 置顶的排前面，其余按 updatedAt 倒序。 */
    fun observe(query: SessionQuery = SessionQuery()): Flow<List<Session>>
    fun observe(id: String): Flow<Session?>
    suspend fun get(id: String): Session?
    suspend fun create(botId: String, title: String, displayMode: com.konglong.kbot.core.session.DisplayMode = com.konglong.kbot.core.session.DisplayMode.MAIN): Session
    suspend fun update(session: Session)
    suspend fun setState(id: String, state: SessionState, lastError: String? = null)
    suspend fun rename(id: String, title: String)
    suspend fun setPinned(id: String, pinned: Boolean)
    suspend fun setArchived(id: String, archived: Boolean)
    suspend fun delete(id: String)
}

/** 一条落库的消息。[seq] 在同一 session 内单调递增。 */
data class StoredMessage(
    val id: Long,
    val sessionId: String,
    val seq: Long,
    val message: ChatMessage,
    val createdAtMillis: Long,
)

interface MessageRepository {
    fun observe(sessionId: String): Flow<List<StoredMessage>>
    suspend fun list(sessionId: String): List<ChatMessage>
    suspend fun append(sessionId: String, message: ChatMessage): StoredMessage
    suspend fun clear(sessionId: String)
}
