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

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memories WHERE bot_id = :botId ORDER BY pinned DESC, updated_at DESC")
    fun observe(botId: String): Flow<List<MemoryEntity>>

    @Query("SELECT * FROM memories WHERE bot_id = :botId ORDER BY pinned DESC, updated_at DESC")
    suspend fun list(botId: String): List<MemoryEntity>

    @Query("SELECT * FROM memories WHERE id = :id")
    suspend fun get(id: String): MemoryEntity?

    @Upsert
    suspend fun upsert(memory: MemoryEntity)

    @Query("DELETE FROM memories WHERE id = :id")
    suspend fun delete(id: String)

    @Query("UPDATE memories SET last_used_at = :at WHERE id IN (:ids)")
    suspend fun markUsed(ids: List<String>, at: Long)
}

@Dao
interface SkillDao {
    @Query("SELECT * FROM skills ORDER BY builtin DESC, name")
    fun observeAll(): Flow<List<SkillEntity>>

    @Query("SELECT * FROM skills WHERE id = :id")
    suspend fun get(id: String): SkillEntity?

    @Query("SELECT * FROM skills WHERE id IN (:ids) ORDER BY name")
    suspend fun getAll(ids: List<String>): List<SkillEntity>

    @Upsert
    suspend fun upsert(skill: SkillEntity)

    @Query("DELETE FROM skills WHERE id = :id")
    suspend fun delete(id: String)

    /** 名字不区分大小写地找一个技能，用来在写入前检查重名。 */
    @Query("SELECT * FROM skills WHERE LOWER(name) = LOWER(:name) LIMIT 1")
    suspend fun findByName(name: String): SkillEntity?

    /** 挂着某个技能的 bot（skill_ids 是逗号分隔的 id，先粗筛，调用方再精确核对）。 */
    @Query("SELECT * FROM bots WHERE skill_ids LIKE '%' || :skillId || '%'")
    suspend fun botsMentioning(skillId: String): List<BotEntity>
}

@Dao
interface AutomationDao {
    @Query("SELECT * FROM automations ORDER BY created_at DESC")
    fun observeAll(): Flow<List<AutomationEntity>>

    @Query("SELECT * FROM automations WHERE bot_id = :botId ORDER BY created_at DESC")
    fun observeByBot(botId: String): Flow<List<AutomationEntity>>

    @Query("SELECT * FROM automations WHERE id = :id")
    suspend fun get(id: String): AutomationEntity?

    @Query("SELECT * FROM automations WHERE enabled = 1")
    suspend fun listEnabled(): List<AutomationEntity>

    @Upsert
    suspend fun upsert(automation: AutomationEntity)

    @Query("DELETE FROM automations WHERE id = :id")
    suspend fun delete(id: String)
}
