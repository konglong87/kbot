package com.konglong.kbot.ui.bots

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.konglong.kbot.AppContainer
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.repo.SessionQuery
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

class BotListViewModel(container: AppContainer) : ViewModel() {
    /** null 表示还在加载。 */
    val bots: StateFlow<List<BotConfig>?> = container.data.bots.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** 每个 bot 名下有多少个 session（含已归档）。 */
    val sessionCounts: StateFlow<Map<String, Int>> = container.data.sessions
        .observe(SessionQuery(includeArchived = true))
        .map { list -> list.groupingBy { it.botId }.eachCount() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())
}
