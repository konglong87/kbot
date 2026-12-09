package com.konglong.kbot.ui.memory

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.konglong.kbot.AppContainer
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.memory.MemoryItem
import com.konglong.kbot.core.memory.MemoryRanker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

class BotMemoryViewModel(container: AppContainer, private val botId: String) : ViewModel() {
    private val repo = container.data.memories

    val bot: StateFlow<BotConfig?> = container.data.bots.observe(botId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** 这个 bot 记住的全部事，null 表示还在加载。 */
    val all: StateFlow<List<MemoryItem>?> = repo.observe(botId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query

    /** 没搜索时是「置顶在前、最近更新在前」，搜索时按相关度。 */
    val visible: StateFlow<List<MemoryItem>?> = combine(all, _query) { items, q ->
        when {
            items == null -> null
            q.isBlank() -> items
            else -> MemoryRanker.rank(items, q, System.currentTimeMillis(), items.size)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun setQuery(q: String) = _query.update { q }

    /** [existing] 为 null 表示新增。 */
    fun save(existing: MemoryItem?, content: String, tagsText: String) {
        val text = content.trim()
        if (text.isEmpty()) return
        val tags = tagsText.split(',', '，', '、').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val now = System.currentTimeMillis()
        viewModelScope.launch {
            repo.upsert(
                existing?.copy(content = text, tags = tags, updatedAtMillis = now)
                    ?: MemoryItem(
                        id = UUID.randomUUID().toString().take(8),
                        botId = botId,
                        content = text,
                        tags = tags,
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
            )
        }
    }

    fun togglePin(item: MemoryItem) {
        viewModelScope.launch { repo.upsert(item.copy(pinned = !item.pinned)) }
    }

    fun delete(item: MemoryItem) {
        viewModelScope.launch { repo.delete(item.id) }
    }
}
