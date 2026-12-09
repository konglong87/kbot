package com.konglong.kbot.data.repo

import com.konglong.kbot.core.memory.MemoryItem
import com.konglong.kbot.core.memory.MemoryRepository
import com.konglong.kbot.data.db.KbotDatabase
import kotlinx.coroutines.flow.Flow

/** W6 实现。构造函数不要改。 */
class RoomMemoryRepository(private val db: KbotDatabase) : MemoryRepository {
    override fun observe(botId: String): Flow<List<MemoryItem>> = TODO("W6 实现")
    override suspend fun get(id: String): MemoryItem? = TODO("W6 实现")
    override suspend fun search(botId: String, query: String, limit: Int): List<MemoryItem> = TODO("W6 实现")
    override suspend fun pinned(botId: String): List<MemoryItem> = TODO("W6 实现")
    override suspend fun upsert(item: MemoryItem): Unit = TODO("W6 实现")
    override suspend fun delete(id: String): Unit = TODO("W6 实现")
    override suspend fun markUsed(ids: Collection<String>, atMillis: Long): Unit = TODO("W6 实现")
}
