package com.konglong.kbot.ui.sessions

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.konglong.kbot.AppContainer
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.repo.SessionQuery
import com.konglong.kbot.core.session.Session
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 列表里的一行：session 加上它所属的 bot（bot 理论上一定在，级联删除保证；取不到时为 null）。 */
data class SessionRow(val session: Session, val bot: BotConfig?)

class SessionListViewModel(private val container: AppContainer) : ViewModel() {
    private val sessionRepo = container.data.sessions

    private val _search = MutableStateFlow("")
    val search: StateFlow<String> = _search

    private val _showArchived = MutableStateFlow(false)
    val showArchived: StateFlow<Boolean> = _showArchived

    val bots: StateFlow<List<BotConfig>> = container.data.bots.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** null 表示还在加载第一批数据，界面不要这时就显示「空列表」。 */
    @OptIn(ExperimentalCoroutinesApi::class)
    val rows: StateFlow<List<SessionRow>?> = combine(_search, _showArchived) { text, archived ->
        SessionQuery(includeArchived = archived, search = text)
    }.flatMapLatest { query ->
        combine(sessionRepo.observe(query), container.data.bots.observeAll()) { sessions, bots ->
            val byId = bots.associateBy { it.id }
            sessions.map { SessionRow(it, byId[it.botId]) }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun setSearch(text: String) {
        _search.value = text
    }

    fun setShowArchived(show: Boolean) {
        _showArchived.value = show
    }

    /** 建好 session 后在主线程回调 [onCreated]，调用方据此跳到聊天页。 */
    fun createSession(botId: String, onCreated: (String) -> Unit) {
        viewModelScope.launch {
            val session = sessionRepo.create(botId, DEFAULT_TITLE)
            onCreated(session.id)
        }
    }

    // 写操作放在应用级作用域里，页面关掉也不会半途取消。
    fun rename(id: String, title: String) {
        container.appScope.launch { sessionRepo.rename(id, title) }
    }

    fun setPinned(id: String, pinned: Boolean) {
        container.appScope.launch { sessionRepo.setPinned(id, pinned) }
    }

    fun setArchived(id: String, archived: Boolean) {
        container.appScope.launch { sessionRepo.setArchived(id, archived) }
    }

    fun delete(id: String) {
        container.appScope.launch { sessionRepo.delete(id) }
    }

    companion object {
        const val DEFAULT_TITLE = "新对话"
    }
}
