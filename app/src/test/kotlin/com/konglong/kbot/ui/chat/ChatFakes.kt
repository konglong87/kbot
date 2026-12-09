package com.konglong.kbot.ui.chat

import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.confirm.ConfirmationDecision
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.repo.BotRepository
import com.konglong.kbot.core.repo.MessageRepository
import com.konglong.kbot.core.repo.SessionQuery
import com.konglong.kbot.core.repo.SessionRepository
import com.konglong.kbot.core.repo.StoredMessage
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.session.DisplayMode
import com.konglong.kbot.core.session.Session
import com.konglong.kbot.core.session.SessionRuntime
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.core.session.UserTurn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

const val SID = "s1"

fun testBot(greeting: String = "你好呀") = BotConfig(
    id = "b1", name = "小助", avatar = Avatar.Emoji("🤖", 0xFF2196F3), persona = "", greeting = greeting,
    createdAtMillis = 0, updatedAtMillis = 0,
)

fun testSession(state: SessionState = SessionState.IDLE, lastError: String? = null, mode: DisplayMode = DisplayMode.MAIN) = Session(
    id = SID, botId = "b1", title = "t", state = state, displayMode = mode, lastError = lastError,
    createdAtMillis = 0, updatedAtMillis = 0,
)

class FakeBots(bot: BotConfig? = testBot()) : BotRepository {
    val current = MutableStateFlow(bot)
    override fun observeAll(): Flow<List<BotConfig>> = current.map { listOfNotNull(it) }
    override fun observe(id: String): Flow<BotConfig?> = current
    override suspend fun get(id: String) = current.value
    override suspend fun upsert(bot: BotConfig) { current.value = bot }
    override suspend fun delete(id: String) { current.value = null }
}

class FakeSessions(session: Session? = testSession()) : SessionRepository {
    val current = MutableStateFlow(session)
    override fun observe(query: SessionQuery): Flow<List<Session>> = current.map { listOfNotNull(it) }
    override fun observe(id: String): Flow<Session?> = current
    override suspend fun get(id: String) = current.value
    override suspend fun create(botId: String, title: String, displayMode: DisplayMode): Session = error("unused")
    override suspend fun update(session: Session) { current.value = session }
    override suspend fun setState(id: String, state: SessionState, lastError: String?) {
        current.value = current.value?.copy(state = state, lastError = lastError)
    }
    override suspend fun rename(id: String, title: String) = Unit
    override suspend fun setPinned(id: String, pinned: Boolean) = Unit
    override suspend fun setArchived(id: String, archived: Boolean) = Unit
    override suspend fun delete(id: String) { current.value = null }
}

class FakeMessages : MessageRepository {
    val all = MutableStateFlow<List<StoredMessage>>(emptyList())
    fun add(message: ChatMessage) {
        val id = all.value.size + 1L
        all.value = all.value + StoredMessage(id, SID, id, message, 0)
    }
    override fun observe(sessionId: String): Flow<List<StoredMessage>> = all
    override suspend fun list(sessionId: String) = all.value.map { it.message }
    override suspend fun append(sessionId: String, message: ChatMessage): StoredMessage { add(message); return all.value.last() }
    override suspend fun clear(sessionId: String) { all.value = emptyList() }
}

class FakeRuntime : SessionRuntime {
    val sent = mutableListOf<UserTurn>()
    var accept = true
    var throwOnSend = false
    val stopped = mutableListOf<String>()
    val resolved = mutableListOf<Pair<String, ConfirmationDecision>>()

    override suspend fun send(sessionId: String, turn: UserTurn): Boolean {
        if (throwOnSend) throw IllegalStateException("boom")
        sent += turn
        return accept
    }
    override fun stop(sessionId: String) { stopped += sessionId }
    override fun resolveConfirmation(requestId: String, decision: ConfirmationDecision) { resolved += requestId to decision }
    override fun displayOf(sessionId: String): DisplayTarget? = null
}
