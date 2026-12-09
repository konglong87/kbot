package com.konglong.kbot.data.repo

import com.konglong.kbot.core.memory.MemoryItem
import com.konglong.kbot.core.memory.MemoryRanker
import com.konglong.kbot.core.memory.MemoryRepository
import com.konglong.kbot.data.db.KbotDatabase
import com.konglong.kbot.data.db.MemoryEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** 长期记忆的 Room 实现。列表顺序是置顶在前、最近更新在前；[search] 的相关度排序见 [MemoryRanker]。 */
class RoomMemoryRepository(private val db: KbotDatabase) : MemoryRepository {
    private val dao get() = db.memories()

    override fun observe(botId: String): Flow<List<MemoryItem>> = dao.observe(botId).map { list -> list.map { it.toItem() } }

    override suspend fun get(id: String): MemoryItem? = dao.get(id)?.toItem()

    override suspend fun search(botId: String, query: String, limit: Int): List<MemoryItem> =
        MemoryRanker.rank(dao.list(botId).map { it.toItem() }, query, System.currentTimeMillis(), limit)

    override suspend fun pinned(botId: String): List<MemoryItem> =
        dao.list(botId).filter { it.pinned }.map { it.toItem() }

    override suspend fun upsert(item: MemoryItem) = dao.upsert(item.toEntity())

    override suspend fun delete(id: String) = dao.delete(id)

    override suspend fun markUsed(ids: Collection<String>, atMillis: Long) {
        // SQLite 一条语句的变量个数有上限，分批更新
        ids.distinct().chunked(MARK_BATCH).forEach { dao.markUsed(it, atMillis) }
    }

    private companion object {
        const val MARK_BATCH = 500
    }
}

private fun MemoryEntity.toItem() = MemoryItem(
    id = id,
    botId = botId,
    content = content,
    tags = tags.split(',').map { it.trim() }.filter { it.isNotEmpty() },
    pinned = pinned,
    createdAtMillis = createdAt,
    updatedAtMillis = updatedAt,
    lastUsedAtMillis = lastUsedAt,
)

/** 标签用逗号拼成一列存，所以标签自己不能带逗号。 */
private fun MemoryItem.toEntity() = MemoryEntity(
    id = id,
    botId = botId,
    content = content,
    tags = tags.map { it.replace(',', ' ').replace('，', ' ').trim() }.filter { it.isNotEmpty() }.distinct().joinToString(","),
    pinned = pinned,
    createdAt = createdAtMillis,
    updatedAt = updatedAtMillis,
    lastUsedAt = lastUsedAtMillis,
)
