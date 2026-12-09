package com.konglong.kbot.core.memory

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

/**
 * 一条长期记忆，属于某个 bot。比如「用户住在杭州」「用户不吃香菜」「用户的车牌是…」。
 * [pinned] 的记忆每次对话都带上；其余按相关度挑几条。
 */
@Serializable
data class MemoryItem(
    val id: String,
    val botId: String,
    val content: String,
    val tags: List<String> = emptyList(),
    val pinned: Boolean = false,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val lastUsedAtMillis: Long? = null,
)

/** 由 :data 实现。 */
interface MemoryRepository {
    fun observe(botId: String): Flow<List<MemoryItem>>
    suspend fun get(id: String): MemoryItem?
    /** 按关键词在内容和标签里找，相关度高的、最近用过的排前面。[query] 为空时返回最近的。 */
    suspend fun search(botId: String, query: String, limit: Int = 8): List<MemoryItem>
    suspend fun pinned(botId: String): List<MemoryItem>
    suspend fun upsert(item: MemoryItem)
    suspend fun delete(id: String)
    suspend fun markUsed(ids: Collection<String>, atMillis: Long)
}
