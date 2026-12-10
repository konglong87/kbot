package com.konglong.kbot.remote

import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.confirm.ConfirmationDecision
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.repo.BotRepository
import com.konglong.kbot.core.repo.MessageRepository
import com.konglong.kbot.core.repo.SessionQuery
import com.konglong.kbot.core.repo.SessionRepository
import com.konglong.kbot.core.repo.StoredMessage
import com.konglong.kbot.core.screen.ActionOutcome
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.ScreenAction
import com.konglong.kbot.core.screen.ScreenController
import com.konglong.kbot.core.screen.ScreenControllerFactory
import com.konglong.kbot.core.screen.ScreenSnapshot
import com.konglong.kbot.core.screen.Screenshot
import com.konglong.kbot.core.session.DisplayMode
import com.konglong.kbot.core.session.Session
import com.konglong.kbot.core.session.SessionRuntime
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.core.session.UserTurn
import com.konglong.kbot.remote.auth.ClientStore
import com.konglong.kbot.remote.auth.StoredClient
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

class InMemoryClientStore(var saved: List<StoredClient> = emptyList()) : ClientStore {
    var saves = 0
    override fun load() = saved
    override fun save(clients: List<StoredClient>) {
        saved = clients
        saves++
    }
}

fun bot(id: String = "b1", name: String = "小助") = BotConfig(
    id = id, name = name, avatar = Avatar.Emoji("🤖", 0xFF90CAF9), persona = "", tone = "简洁", greeting = "你好",
    createdAtMillis = 1, updatedAtMillis = 1,
)

class FakeBots(vararg initial: BotConfig) : BotRepository {
    private val all = MutableStateFlow(initial.toList())
    override fun observeAll(): Flow<List<BotConfig>> = all
    override fun observe(id: String): Flow<BotConfig?> = all.map { l -> l.firstOrNull { it.id == id } }
    override suspend fun get(id: String) = all.value.firstOrNull { it.id == id }
    override suspend fun upsert(bot: BotConfig) { all.value = all.value.filter { it.id != bot.id } + bot }
    override suspend fun delete(id: String) { all.value = all.value.filter { it.id != id } }
}

class FakeSessions : SessionRepository {
    val all = MutableStateFlow<List<Session>>(emptyList())
    private var counter = 0
    var clock = 1000L

    override fun observe(query: SessionQuery): Flow<List<Session>> = all.map { list ->
        list.filter { (query.botId == null || it.botId == query.botId) && (query.includeArchived || !it.archived) }
            .filter { query.search.isEmpty() || it.title.contains(query.search) }
            .sortedWith(compareByDescending<Session> { it.pinned }.thenByDescending { it.updatedAtMillis })
    }
    override fun observe(id: String): Flow<Session?> = all.map { l -> l.firstOrNull { it.id == id } }
    override suspend fun get(id: String) = all.value.firstOrNull { it.id == id }
    override suspend fun create(botId: String, title: String, displayMode: DisplayMode): Session {
        val s = Session("s${++counter}", botId, title, displayMode = displayMode, createdAtMillis = clock, updatedAtMillis = clock++)
        all.value = all.value + s
        return s
    }
    override suspend fun update(session: Session) = mutate(session.id) { session }
    override suspend fun setState(id: String, state: SessionState, lastError: String?) = mutate(id) { it.copy(state = state, lastError = lastError) }
    override suspend fun rename(id: String, title: String) = mutate(id) { it.copy(title = title) }
    override suspend fun setPinned(id: String, pinned: Boolean) = mutate(id) { it.copy(pinned = pinned) }
    override suspend fun setArchived(id: String, archived: Boolean) = mutate(id) { it.copy(archived = archived) }
    override suspend fun delete(id: String) { all.value = all.value.filter { it.id != id } }
    private fun mutate(id: String, f: (Session) -> Session) { all.value = all.value.map { if (it.id == id) f(it) else it } }
}

class FakeMessages : MessageRepository {
    private val map = HashMap<String, MutableList<ChatMessage>>()
    override fun observe(sessionId: String): Flow<List<StoredMessage>> = throw UnsupportedOperationException()
    override suspend fun list(sessionId: String) = map[sessionId]?.toList().orEmpty()
    override suspend fun append(sessionId: String, message: ChatMessage): StoredMessage {
        val l = map.getOrPut(sessionId) { mutableListOf() }
        l.add(message)
        return StoredMessage(l.size.toLong(), sessionId, l.size.toLong(), message, 0)
    }
    override suspend fun clear(sessionId: String) { map.remove(sessionId) }
}

class FakeRuntime : SessionRuntime {
    val sent = mutableListOf<Pair<String, String>>()
    val stopped = mutableListOf<String>()
    val resolved = mutableListOf<Pair<String, ConfirmationDecision>>()
    val displays = HashMap<String, DisplayTarget>()
    var accept = true
    override suspend fun send(sessionId: String, turn: UserTurn): Boolean {
        sent += sessionId to turn.text
        return accept
    }
    override fun stop(sessionId: String) { stopped += sessionId }
    override fun resolveConfirmation(requestId: String, decision: ConfirmationDecision) { resolved += requestId to decision }
    override fun displayOf(sessionId: String) = displays[sessionId]
}

class FakeScreens(var bytes: ByteArray? = byteArrayOf(1, 2, 3)) : ScreenControllerFactory {
    var captures = 0
    var delayMillis = 0L
    override fun create(target: DisplayTarget): ScreenController = object : ScreenController {
        override val target = target
        override suspend fun read(): ScreenSnapshot = throw UnsupportedOperationException()
        override suspend fun perform(action: ScreenAction): ActionOutcome = throw UnsupportedOperationException()
        override suspend fun screenshot(): Screenshot? {
            captures++
            if (delayMillis > 0) kotlinx.coroutines.delay(delayMillis)
            return bytes?.let { Screenshot("image/png", it, 1080, 2400) }
        }
    }
}
