package com.konglong.kbot.data.repo

import androidx.room.withTransaction
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.repo.BotRepository
import com.konglong.kbot.core.repo.MessageRepository
import com.konglong.kbot.core.repo.SessionQuery
import com.konglong.kbot.core.repo.SessionRepository
import com.konglong.kbot.core.repo.StoredMessage
import com.konglong.kbot.core.session.DisplayMode
import com.konglong.kbot.core.session.Session
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.data.db.KbotDatabase
import com.konglong.kbot.data.toChatMessage
import com.konglong.kbot.data.toDomain
import com.konglong.kbot.data.toEntity
import com.konglong.kbot.data.toStored
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

internal class RoomBotRepository(private val db: KbotDatabase) : BotRepository {
    private val dao = db.bots()

    override fun observeAll(): Flow<List<BotConfig>> = dao.observeAll().map { list -> list.map { it.toDomain() } }

    override fun observe(id: String): Flow<BotConfig?> = dao.observe(id).map { it?.toDomain() }

    override suspend fun get(id: String): BotConfig? = dao.get(id)?.toDomain()

    override suspend fun upsert(bot: BotConfig) = dao.upsert(bot.toEntity())

    override suspend fun delete(id: String) = dao.delete(id)
}

internal class RoomSessionRepository(
    private val db: KbotDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : SessionRepository {
    private val dao = db.sessions()

    override fun observe(query: SessionQuery): Flow<List<Session>> =
        dao.observe(query.botId, query.includeArchived, query.search.trim()).map { list -> list.map { it.toDomain() } }

    override fun observe(id: String): Flow<Session?> = dao.observe(id).map { it?.toDomain() }

    override suspend fun get(id: String): Session? = dao.get(id)?.toDomain()

    override suspend fun create(botId: String, title: String, displayMode: DisplayMode): Session {
        val now = clock()
        val session = Session(
            id = newId(),
            botId = botId,
            title = title,
            displayMode = displayMode,
            createdAtMillis = now,
            updatedAtMillis = now,
        )
        dao.upsert(session.toEntity())
        return session
    }

    override suspend fun update(session: Session) = dao.upsert(session.toEntity())

    /** 状态变化算一次活动，会刷新更新时间。 */
    override suspend fun setState(id: String, state: SessionState, lastError: String?) = modify(id, touch = true) {
        it.copy(state = state, lastError = lastError)
    }

    // 改名、置顶、归档是整理动作，不改更新时间，免得列表顺序被整理动作打乱。
    override suspend fun rename(id: String, title: String) = modify(id) { it.copy(title = title) }

    override suspend fun setPinned(id: String, pinned: Boolean) = modify(id) { it.copy(pinned = pinned) }

    override suspend fun setArchived(id: String, archived: Boolean) = modify(id) { it.copy(archived = archived) }

    override suspend fun delete(id: String) = dao.delete(id)

    private suspend fun modify(id: String, touch: Boolean = false, change: (Session) -> Session) {
        db.withTransaction {
            val current = dao.get(id)?.toDomain() ?: return@withTransaction
            val changed = change(current)
            dao.upsert((if (touch) changed.copy(updatedAtMillis = clock()) else changed).toEntity())
        }
    }
}

internal class RoomMessageRepository(
    private val db: KbotDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
) : MessageRepository {
    private val dao = db.messages()
    private val sessionDao = db.sessions()

    override fun observe(sessionId: String): Flow<List<StoredMessage>> = dao.observe(sessionId).map { list -> list.map { it.toStored() } }

    override suspend fun list(sessionId: String): List<ChatMessage> = dao.list(sessionId).map { it.toChatMessage() }

    /** 落库并顺手刷新所属 session 的摘要和更新时间，两步在同一个事务里。 */
    override suspend fun append(sessionId: String, message: ChatMessage): StoredMessage = db.withTransaction {
        val now = clock()
        val stored = dao.appendNext(message.toEntity(sessionId, now)).toStored()
        val preview = previewOf(message)
        if (preview.isNotEmpty()) sessionDao.touch(sessionId, preview, now) else sessionDao.touchTime(sessionId, now)
        stored
    }

    override suspend fun clear(sessionId: String) {
        db.withTransaction {
            dao.clear(sessionId)
            sessionDao.touch(sessionId, "", clock())
        }
    }

    companion object {
        const val PREVIEW_MAX = 80

        /** 列表里的一行摘要：只取文字、压成一行、截断；纯工具消息返回空串（不覆盖旧摘要）。 */
        internal fun previewOf(message: ChatMessage): String {
            val oneLine = message.text.trim().replace(Regex("\\s+"), " ")
            return if (oneLine.length <= PREVIEW_MAX) oneLine else oneLine.take(PREVIEW_MAX - 1) + "…"
        }
    }
}
