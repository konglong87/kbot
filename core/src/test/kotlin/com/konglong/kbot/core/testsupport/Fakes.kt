package com.konglong.kbot.core.testsupport

import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.bot.ModelRef
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.model.ModelException
import com.konglong.kbot.core.model.ModelProvider
import com.konglong.kbot.core.model.ModelRequest
import com.konglong.kbot.core.model.ModelResponse
import com.konglong.kbot.core.model.ModelStreamEvent
import com.konglong.kbot.core.model.ProviderConfig
import com.konglong.kbot.core.model.ProviderKind
import com.konglong.kbot.core.model.Role
import com.konglong.kbot.core.model.StopReason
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
import com.konglong.kbot.core.screen.VirtualDisplayHandle
import com.konglong.kbot.core.screen.VirtualDisplayHost
import com.konglong.kbot.core.screen.VirtualDisplaySpec
import com.konglong.kbot.core.session.DisplayMode
import com.konglong.kbot.core.session.Session
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.core.settings.ModelSettings
import com.konglong.kbot.core.settings.ProviderSettings
import com.konglong.kbot.core.tool.Tool
import com.konglong.kbot.core.tool.ToolCall
import com.konglong.kbot.core.tool.ToolContext
import com.konglong.kbot.core.tool.ToolResult
import com.konglong.kbot.core.tool.ToolSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// ---- 内存仓库 ----

class InMemoryBots : BotRepository {
    private val state = MutableStateFlow<Map<String, BotConfig>>(emptyMap())
    override fun observeAll(): Flow<List<BotConfig>> = state.map { it.values.toList() }
    override fun observe(id: String): Flow<BotConfig?> = state.map { it[id] }
    override suspend fun get(id: String) = state.value[id]
    override suspend fun upsert(bot: BotConfig) { state.value = state.value + (bot.id to bot) }
    override suspend fun delete(id: String) { state.value = state.value - id }
}

class InMemorySessions : SessionRepository {
    private val state = MutableStateFlow<List<Session>>(emptyList())
    private var counter = 0

    override fun observe(query: SessionQuery): Flow<List<Session>> = state.map { list ->
        list.filter { (query.botId == null || it.botId == query.botId) && (query.includeArchived || !it.archived) }
    }
    override fun observe(id: String): Flow<Session?> = state.map { list -> list.firstOrNull { it.id == id } }
    override suspend fun get(id: String) = state.value.firstOrNull { it.id == id }

    override suspend fun create(botId: String, title: String, displayMode: DisplayMode): Session {
        val s = Session("s${++counter}", botId, title, displayMode = displayMode, createdAtMillis = 0, updatedAtMillis = 0)
        state.value = state.value + s
        return s
    }

    fun add(session: Session) { state.value = state.value + session }
    override suspend fun update(session: Session) { state.value = state.value.map { if (it.id == session.id) session else it } }
    override suspend fun setState(id: String, state: SessionState, lastError: String?) {
        this.state.value = this.state.value.map { if (it.id == id) it.copy(state = state, lastError = lastError) else it }
    }
    override suspend fun rename(id: String, title: String) { state.value = state.value.map { if (it.id == id) it.copy(title = title) else it } }
    override suspend fun setPinned(id: String, pinned: Boolean) { state.value = state.value.map { if (it.id == id) it.copy(pinned = pinned) else it } }
    override suspend fun setArchived(id: String, archived: Boolean) { state.value = state.value.map { if (it.id == id) it.copy(archived = archived) else it } }
    override suspend fun delete(id: String) { state.value = state.value.filterNot { it.id == id } }
}

class InMemoryMessages : MessageRepository {
    private val state = MutableStateFlow<Map<String, List<StoredMessage>>>(emptyMap())
    private var nextId = 1L
    override fun observe(sessionId: String): Flow<List<StoredMessage>> = state.map { it[sessionId].orEmpty() }
    override suspend fun list(sessionId: String): List<ChatMessage> = state.value[sessionId].orEmpty().map { it.message }
    override suspend fun append(sessionId: String, message: ChatMessage): StoredMessage {
        val current = state.value[sessionId].orEmpty()
        val stored = StoredMessage(nextId++, sessionId, current.size + 1L, message, 0)
        state.value = state.value + (sessionId to current + stored)
        return stored
    }
    override suspend fun clear(sessionId: String) { state.value = state.value - sessionId }
}

class FakeSettings(
    var configs: MutableMap<ProviderKind, ProviderConfig> = mutableMapOf(),
    var fallbackRoutes: List<com.konglong.kbot.core.settings.ModelRoute> = emptyList(),
) : ModelSettings {
    override fun observe(): Flow<List<ProviderSettings>> = emptyFlow()
    override suspend fun save(settings: ProviderSettings, apiKey: String?) = Unit
    override suspend fun resolve(kind: ProviderKind) = configs[kind]
    override suspend fun fallbacks() = fallbackRoutes
}

// ---- 假模型 ----

/** 脚本里的一步：要么给出完整回复，要么抛错。 */
sealed interface Step {
    class Reply(val events: List<ModelStreamEvent>) : Step
    class Fail(val error: Throwable) : Step
}

fun reply(text: String = "", calls: List<ContentBlock.ToolUse> = emptyList(), stop: StopReason? = null): Step.Reply {
    val content = buildList<ContentBlock> {
        if (text.isNotEmpty()) add(ContentBlock.Text(text))
        addAll(calls)
    }
    val events = buildList<ModelStreamEvent> {
        if (text.isNotEmpty()) add(ModelStreamEvent.TextDelta(text))
        calls.forEach { add(ModelStreamEvent.ToolUseStarted(it.id, it.name)) }
        add(ModelStreamEvent.Completed(ModelResponse(ChatMessage(Role.ASSISTANT, content), stop ?: if (calls.isEmpty()) StopReason.END_TURN else StopReason.TOOL_USE)))
    }
    return Step.Reply(events)
}

fun toolUse(id: String, name: String, vararg args: Pair<String, String>) =
    ContentBlock.ToolUse(id, name, buildJsonObject { args.forEach { (k, v) -> put(k, v) } })

fun failWith(kind: ModelException.Kind, retryAfterMillis: Long? = null) =
    Step.Fail(ModelException(kind, "出错了 $kind", retryAfterMillis))

/** 每次调用由 [handler] 决定回什么；同时记下所有请求。 */
class FunctionProvider(private val handler: suspend (ModelRequest) -> Step) : ModelProvider {
    override val kind = ProviderKind.FAKE
    val requests = mutableListOf<ModelRequest>()
    override fun stream(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        requests += request
        when (val step = handler(request)) {
            is Step.Reply -> step.events.forEach { emit(it) }
            is Step.Fail -> throw step.error
        }
    }
}

/** 按顺序放出脚本里的每一步。 */
fun scriptedProvider(vararg steps: Step): FunctionProvider {
    val queue = ArrayDeque(steps.toList())
    return FunctionProvider { queue.removeFirstOrNull() ?: error("脚本用完了") }
}

// ---- 假工具 ----

class FakeTool(
    name: String,
    group: String = "phone",
    private val body: suspend (ToolCall, ToolContext) -> ToolResult = { _, _ -> ToolResult.text("ok") },
) : Tool {
    override val spec = ToolSpec(name, "测试工具 $name", JsonObject(emptyMap()), group)
    val calls = mutableListOf<ToolCall>()
    override suspend fun execute(call: ToolCall, context: ToolContext): ToolResult {
        calls += call
        return body(call, context)
    }
}

// ---- 假屏幕 ----

class FakeScreenController(override val target: DisplayTarget) : ScreenController {
    override suspend fun read(): ScreenSnapshot = ScreenSnapshot(target, "pkg", 1080, 2340, emptyList(), "屏幕", 0)
    override suspend fun perform(action: ScreenAction) = ActionOutcome(true)
    override suspend fun screenshot(): Screenshot? = null
}

class FakeScreenFactory : ScreenControllerFactory {
    val created = mutableListOf<DisplayTarget>()
    override fun create(target: DisplayTarget): ScreenController {
        created += target
        return FakeScreenController(target)
    }
}

class FakeVirtualDisplayHost(var available: Boolean = true, var failCreate: Boolean = false) : VirtualDisplayHost {
    val createdSpecs = mutableListOf<VirtualDisplaySpec>()
    val released = mutableListOf<Int>()
    private var nextId = 100
    override suspend fun isAvailable() = available
    override suspend fun create(spec: VirtualDisplaySpec): VirtualDisplayHandle {
        if (failCreate) error("shell 拒绝了")
        createdSpecs += spec
        return VirtualDisplayHandle(nextId++, spec)
    }
    override suspend fun release(displayId: Int) { released += displayId }
    override suspend fun launchApp(displayId: Int, packageName: String) = ActionOutcome(true)
}

// ---- 常用对象 ----

fun testBot(
    id: String = "b1",
    groups: Set<String> = setOf("phone"),
    provider: ProviderKind = ProviderKind.FAKE,
) = BotConfig(
    id = id,
    name = "小可",
    avatar = Avatar.Emoji("🤖", 0xFF000000),
    persona = "你是一个爱帮忙的小助手，说话利落。",
    tone = "轻松随和",
    model = ModelRef(provider, null),
    enabledToolGroups = groups,
    createdAtMillis = 0,
    updatedAtMillis = 0,
)
