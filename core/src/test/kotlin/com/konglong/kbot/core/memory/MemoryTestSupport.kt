package com.konglong.kbot.core.memory

import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.confirm.ConfirmationGate
import com.konglong.kbot.core.screen.ScreenController
import com.konglong.kbot.core.session.Session
import com.konglong.kbot.core.tool.ToolContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** 内存假仓库，排序直接用真实的 [MemoryRanker]。 */
class FakeMemoryRepository(var now: () -> Long = { 1_000_000L }) : MemoryRepository {
    private val items = MutableStateFlow<List<MemoryItem>>(emptyList())
    val all: List<MemoryItem> get() = items.value
    val usedLog = mutableListOf<Pair<Collection<String>, Long>>()

    override fun observe(botId: String): Flow<List<MemoryItem>> = items.map { l -> l.filter { it.botId == botId } }
    override suspend fun get(id: String) = all.firstOrNull { it.id == id }
    override suspend fun search(botId: String, query: String, limit: Int) =
        MemoryRanker.rank(all.filter { it.botId == botId }, query, now(), limit)
    override suspend fun pinned(botId: String) = all.filter { it.botId == botId && it.pinned }
    override suspend fun upsert(item: MemoryItem) {
        items.value = all.filterNot { it.id == item.id } + item
    }
    override suspend fun delete(id: String) {
        items.value = all.filterNot { it.id == id }
    }
    override suspend fun markUsed(ids: Collection<String>, atMillis: Long) {
        usedLog += ids to atMillis
        items.value = all.map { if (it.id in ids) it.copy(lastUsedAtMillis = atMillis) else it }
    }
}

fun memoryItem(
    id: String,
    content: String,
    botId: String = "b1",
    tags: List<String> = emptyList(),
    pinned: Boolean = false,
    updated: Long = 1_000_000L,
    lastUsed: Long? = null,
) = MemoryItem(id, botId, content, tags, pinned, createdAtMillis = updated, updatedAtMillis = updated, lastUsedAtMillis = lastUsed)

class MemoryToolContext(override val botId: String = "b1") : ToolContext {
    override val sessionId = "s1"
    val asked = mutableListOf<com.konglong.kbot.core.confirm.ConfirmationRequest>()
    var decision = com.konglong.kbot.core.confirm.ConfirmationDecision.APPROVED
    override val confirmations = ConfirmationGate { r -> asked += r; decision }
    override suspend fun screen(): ScreenController = error("记忆工具不该碰屏幕")
}

fun testBot(groups: Set<String>, id: String = "b1") = BotConfig(
    id = id, name = "测试", avatar = Avatar.Emoji("🙂", 0xFF000000), persona = "p",
    enabledToolGroups = groups, createdAtMillis = 1, updatedAtMillis = 1,
)

fun testSession(botId: String = "b1") = Session(id = "s1", botId = botId, title = "t", createdAtMillis = 1, updatedAtMillis = 1)
