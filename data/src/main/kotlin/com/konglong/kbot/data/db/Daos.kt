package com.konglong.kbot.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface BotDao {
    @Query("SELECT * FROM bots ORDER BY created_at")
    fun observeAll(): Flow<List<BotEntity>>

    @Query("SELECT * FROM bots WHERE id = :id")
    fun observe(id: String): Flow<BotEntity?>

    @Query("SELECT * FROM bots WHERE id = :id")
    suspend fun get(id: String): BotEntity?

    @Upsert
    suspend fun upsert(bot: BotEntity)

    @Query("DELETE FROM bots WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface SessionDao {
    @Query(
        """
        SELECT * FROM sessions
        WHERE (:botId IS NULL OR bot_id = :botId)
          AND (:includeArchived OR archived = 0)
          AND (:search = '' OR title LIKE '%' || :search || '%' OR last_preview LIKE '%' || :search || '%')
        ORDER BY pinned DESC, updated_at DESC
        """
    )
    fun observe(botId: String?, includeArchived: Boolean, search: String): Flow<List<SessionEntity>>

    @Query("SELECT * FROM sessions WHERE id = :id")
    fun observe(id: String): Flow<SessionEntity?>

    @Query("SELECT * FROM sessions WHERE id = :id")
    suspend fun get(id: String): SessionEntity?

    @Upsert
    suspend fun upsert(session: SessionEntity)

    @Query("DELETE FROM sessions WHERE id = :id")
    suspend fun delete(id: String)

    /** 有新消息时刷新摘要和更新时间。 */
    @Query("UPDATE sessions SET last_preview = :preview, updated_at = :now WHERE id = :id")
    suspend fun touch(id: String, preview: String, now: Long)

    @Query("UPDATE sessions SET updated_at = :now WHERE id = :id")
    suspend fun touchTime(id: String, now: Long)
}

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE session_id = :sessionId ORDER BY seq")
    fun observe(sessionId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE session_id = :sessionId ORDER BY seq")
    suspend fun list(sessionId: String): List<MessageEntity>

    @Query("SELECT COALESCE(MAX(seq), 0) FROM messages WHERE session_id = :sessionId")
    suspend fun maxSeq(sessionId: String): Long

    @androidx.room.Insert
    suspend fun insert(message: MessageEntity): Long

    @Query("DELETE FROM messages WHERE session_id = :sessionId")
    suspend fun clear(sessionId: String)

    /** 在同一事务里取下一个 seq 并插入，保证 seq 单调。 */
    @Transaction
    suspend fun appendNext(template: MessageEntity): MessageEntity {
        val next = template.copy(seq = maxSeq(template.sessionId) + 1)
        val id = insert(next)
        return next.copy(id = id)
    }
}
