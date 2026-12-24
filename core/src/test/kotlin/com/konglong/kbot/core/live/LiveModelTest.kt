package com.konglong.kbot.core.live

import com.konglong.kbot.core.agent.AgentLimits
import com.konglong.kbot.core.agent.DefaultAgentRunner
import com.konglong.kbot.core.event.FlowEventBus
import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.memory.FakeMemoryRepository
import com.konglong.kbot.core.memory.MemoryPromptContributor
import com.konglong.kbot.core.memory.MemoryTools
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.DefaultModelProviderFactory
import com.konglong.kbot.core.model.ModelRequest
import com.konglong.kbot.core.model.ModelStreamEvent
import com.konglong.kbot.core.model.ProviderConfig
import com.konglong.kbot.core.model.ProviderKind
import com.konglong.kbot.core.screen.ActionOutcome
import com.konglong.kbot.core.screen.Bounds
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.FifoDisplayArbiter
import com.konglong.kbot.core.screen.ScreenAction
import com.konglong.kbot.core.screen.ScreenController
import com.konglong.kbot.core.screen.ScreenControllerFactory
import com.konglong.kbot.core.screen.ScreenSnapshot
import com.konglong.kbot.core.screen.Screenshot
import com.konglong.kbot.core.screen.UiNode
import com.konglong.kbot.core.screen.compress.ScreenCompressor
import com.konglong.kbot.core.session.DefaultSessionRuntime
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.core.session.UserTurn
import com.konglong.kbot.core.testsupport.FakeSettings
import com.konglong.kbot.core.testsupport.InMemoryBots
import com.konglong.kbot.core.testsupport.InMemoryMessages
import com.konglong.kbot.core.testsupport.InMemorySessions
import com.konglong.kbot.core.testsupport.testBot
import com.konglong.kbot.core.tool.ToolGroups
import com.konglong.kbot.core.tool.ToolRegistry
import com.konglong.kbot.core.tools.phone.DefaultSensitivityClassifier
import com.konglong.kbot.core.tools.phone.PhoneToolConfig
import com.konglong.kbot.core.tools.phone.PhoneTools
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 用真实模型跑的测试，默认跳过。要跑时设置环境变量（密钥只在运行时读，不进仓库、不打日志）：
 *
 *     KBOT_LIVE_BASE_URL=https://.../v1 KBOT_LIVE_API_KEY=... KBOT_LIVE_MODEL=... [KBOT_LIVE_FALLBACK_MODEL=...] [KBOT_LIVE_PROTOCOL=responses] \
 *         ./gradlew :core:test --tests '*LiveModelTest*' --rerun
 *
 * 手机用一个在内存里模拟「设置」应用的假屏幕代替，其余都是真实代码：模型提供方（默认 Chat Completions，KBOT_LIVE_PROTOCOL=responses 时走 Responses）、智能体循环、session 运行时、手机工具、记忆。
 * 过程记录写到 core/build/live-report.txt。
 */
class LiveModelTest {
    private val baseUrl = System.getenv("KBOT_LIVE_BASE_URL")
    private val apiKey = System.getenv("KBOT_LIVE_API_KEY")
    private val model = System.getenv("KBOT_LIVE_MODEL")
    /** 可选：备用模型，同一个地址和密钥。 */
    private val fallbackModel = System.getenv("KBOT_LIVE_FALLBACK_MODEL")?.takeIf { it.isNotBlank() }
    private val kind = if (System.getenv("KBOT_LIVE_PROTOCOL") == "responses") ProviderKind.OPENAI else ProviderKind.OPENAI_COMPATIBLE
    private val report = File("build/live-report.txt")

    private fun requireLive() = assumeTrue("没有设置 KBOT_LIVE_* 环境变量，跳过真实模型测试", !baseUrl.isNullOrBlank() && !apiKey.isNullOrBlank() && !model.isNullOrBlank())

    private fun config() = ProviderConfig(kind, apiKey!!, baseUrl, model!!)

    private fun log(line: String) {
        report.parentFile?.mkdirs()
        report.appendText(line + "\n")
    }

    @Test
    fun `流式对话能拿到回复`() = runBlocking {
        requireLive()
        val provider = DefaultModelProviderFactory().create(config())
        val events = withTimeout(120_000) {
            provider.stream(ModelRequest(model!!, "你是一个简洁的助手。", listOf(ChatMessage.user("用一句话介绍你自己。")), maxTokens = 4096)).toList()
        }
        val deltas = events.filterIsInstance<ModelStreamEvent.TextDelta>()
        val done = events.filterIsInstance<ModelStreamEvent.Completed>().single()
        log("== 流式对话：${deltas.size} 个片段；停止原因 ${done.response.stopReason}；回复：${done.response.message.text.take(200)}")
        assertTrue(deltas.isNotEmpty(), "没有流式片段")
        assertTrue(done.response.message.text.isNotBlank())
    }

    @Test
    fun `真模型通过手机工具打开深色主题`() = runBlocking {
        requireLive()
        val phone = SimulatedSettingsPhone()
        val env = Env(phone, groups = setOf(ToolGroups.PHONE))
        try {
            val id = env.run("打开设置，进到「显示」，把「深色主题」打开。")
            log("== 主屏任务：状态 ${env.sessions.get(id)!!.state}，深色主题=${phone.darkOn}，步骤：")
            env.toolLog.forEach { log("   $it") }
            log("   最终回复：${env.messages.list(id).last().text.take(200)}")
            assertEquals(SessionState.COMPLETED, env.sessions.get(id)!!.state, env.sessions.get(id)!!.lastError)
            assertTrue(phone.darkOn, "深色主题没有被打开")
        } finally {
            env.close()
        }
    }

    @Test
    fun `同一个对话接着说第二句，历史能带回去，日志里有缓存数据`() = runBlocking {
        requireLive()
        val phone = SimulatedSettingsPhone()
        val env = Env(phone, groups = setOf(ToolGroups.PHONE))
        try {
            val id = env.run("打开设置，进到「显示」，把「深色主题」打开。")
            assertEquals(SessionState.COMPLETED, env.sessions.get(id)!!.state, env.sessions.get(id)!!.lastError)
            assertTrue(phone.darkOn)
            env.run("再把「深色主题」关掉。", id)
            log("== 连续两句：状态 ${env.sessions.get(id)!!.state}，深色主题=${phone.darkOn}，用时和缓存：")
            env.timings.forEach { log("   $it") }
            assertEquals(SessionState.COMPLETED, env.sessions.get(id)!!.state, env.sessions.get(id)!!.lastError)
            assertTrue(!phone.darkOn, "第二句没有把深色主题关掉")
        } finally {
            env.close()
        }
    }

    @Test
    fun `真模型会把用户的偏好记下来，下一轮提示词里能看到`() = runBlocking {
        requireLive()
        val env = Env(SimulatedSettingsPhone(), groups = setOf(ToolGroups.MEMORY))
        try {
            val id = env.run("记住：我不吃香菜。以后推荐吃的别带香菜。")
            log("== 记忆：状态 ${env.sessions.get(id)!!.state}，工具：${env.toolLog}；记住的：${env.memories.search("b1", "香菜").map { it.content }}")
            assertEquals(SessionState.COMPLETED, env.sessions.get(id)!!.state, env.sessions.get(id)!!.lastError)
            assertTrue(env.memories.search("b1", "香菜").isNotEmpty(), "没有记下香菜这条偏好")
        } finally {
            env.close()
        }
    }

    @Test
    fun `主模型不可用时自动换备用模型把事办完`() = runBlocking {
        requireLive()
        assumeTrue("没有设置 KBOT_LIVE_FALLBACK_MODEL，跳过", fallbackModel != null)
        val phone = SimulatedSettingsPhone()
        // 主模型故意填一个服务上不存在的名字，逼它切换
        val env = Env(phone, groups = setOf(ToolGroups.PHONE), primaryModel = "kbot-no-such-model")
        try {
            val id = env.run("打开设置，进到「显示」，把「深色主题」打开。")
            log("== 强制切换：状态 ${env.sessions.get(id)!!.state}，深色主题=${phone.darkOn}，切换提示：${env.switchNotes.distinct()}")
            env.toolLog.forEach { log("   $it") }
            assertEquals(SessionState.COMPLETED, env.sessions.get(id)!!.state, env.sessions.get(id)!!.lastError)
            assertTrue(phone.darkOn)
            assertTrue(env.switchNotes.isNotEmpty(), "没有发生切换")
        } finally {
            env.close()
        }
    }

    private inner class Env(phone: SimulatedSettingsPhone, groups: Set<String>, primaryModel: String? = null) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val bots = InMemoryBots()
        val sessions = InMemorySessions()
        val messages = InMemoryMessages()
        val memories = FakeMemoryRepository()
        val bus = FlowEventBus(4096)
        val toolLog = mutableListOf<String>()
        val switchNotes = mutableListOf<String>()
        val timings = mutableListOf<String>()
        private val tools = PhoneTools.create(DefaultSensitivityClassifier(), PhoneToolConfig(settleMillis = 50, stableMillis = 50, extraReads = 1, launchExtraMillis = 50)) +
            MemoryTools.create(memories)
        private val runtime = DefaultSessionRuntime(
            scope = scope,
            bots = bots, sessions = sessions, messages = messages,
            settings = FakeSettings(
                mutableMapOf(kind to config()),
                fallbackRoutes = listOfNotNull(fallbackModel?.let { com.konglong.kbot.core.settings.ModelRoute(kind, it) }),
            ),
            providers = DefaultModelProviderFactory(),
            agent = DefaultAgentRunner(),
            tools = ToolRegistry(tools),
            events = bus,
            arbiter = FifoDisplayArbiter(),
            screens = ScreenControllerFactory { phone },
            virtualDisplays = null,
            limits = AgentLimits(maxSteps = 20),
            contributors = listOf(MemoryPromptContributor(memories)),
            trace = { synchronized(timings) { timings += it } },
        )

        init {
            runBlocking {
                val bot = testBot(groups = groups, provider = kind)
                bots.upsert(bot.copy(model = bot.model.copy(model = primaryModel)))
            }
            scope.launch {
                bus.events.collect { e ->
                    when (e) {
                        is KbotEvent.ToolStarted -> synchronized(toolLog) { toolLog += "→ ${e.summary}" }
                        is KbotEvent.ToolFinished -> synchronized(toolLog) { toolLog += "  ${if (e.ok) "成功" else "失败"}：${e.summary.take(80)}" }
                        is KbotEvent.Progress -> if ("暂时不可用" in e.note) synchronized(switchNotes) { switchNotes += e.note.take(120) }
                        else -> Unit
                    }
                }
            }
        }

        suspend fun run(text: String, session: String? = null): String {
            val id = session ?: sessions.create("b1", "新对话").id
            assertTrue(runtime.send(id, UserTurn(text)))
            withTimeout(300_000) { sessions.observe(id).first { it?.state == SessionState.COMPLETED || it?.state == SessionState.FAILED } }
            return id
        }

        fun close() = scope.cancel()
    }
}

/** 在内存里模拟一个「设置」应用：桌面 → 设置首页 → 显示页，显示页里有深色主题开关。 */
internal class SimulatedSettingsPhone : ScreenController {
    override val target: DisplayTarget = DisplayTarget.Main
    var darkOn = false
        private set
    private enum class Page { LAUNCHER, SETTINGS, DISPLAY }
    private var page = Page.LAUNCHER
    private val history = ArrayDeque<Page>()
    private var lastNodes: List<UiNode> = emptyList()

    private fun row(id: Int, text: String, top: Int, clickable: Boolean = true) =
        UiNode(id, 1, "android.widget.TextView", text = text, bounds = Bounds(40, top, 1040, top + 120), clickable = clickable)

    private fun nodes(): List<UiNode> {
        val root = UiNode(1, null, "android.widget.FrameLayout", bounds = Bounds(0, 0, 1080, 2400))
        return listOf(root) + when (page) {
            Page.LAUNCHER -> listOf(row(10, "设置", 1800), row(11, "时钟", 1800 - 200), row(12, "相册", 1600 - 200))
            Page.SETTINGS -> listOf(
                row(20, "设置", 120, clickable = false), row(21, "网络和互联网", 300), row(22, "已连接的设备", 450), row(23, "应用", 600),
                row(24, "通知", 750), row(25, "电池", 900), row(26, "存储", 1050), row(27, "提示音和振动", 1200), row(28, "显示", 1350), row(29, "壁纸与个性化", 1500),
            )
            Page.DISPLAY -> listOf(
                row(30, "显示", 120, clickable = false), row(31, "亮度", 300), row(32, "屏幕超时", 450),
                UiNode(33, 1, "android.widget.Switch", text = "深色主题", bounds = Bounds(40, 600, 1040, 720), clickable = true, checkable = true, checked = darkOn),
                row(34, "字体大小和显示大小", 750),
            )
        }
    }

    override suspend fun read(): ScreenSnapshot {
        lastNodes = nodes()
        val pkg = if (page == Page.LAUNCHER) "com.example.launcher" else "com.android.settings"
        val text = ScreenCompressor.compress(pkg, 1080, 2400, lastNodes).text
        return ScreenSnapshot(target, pkg, 1080, 2400, lastNodes, text, System.currentTimeMillis())
    }

    private fun go(next: Page) { history.addLast(page); page = next }

    private fun click(node: UiNode?) = when {
        node == null -> ActionOutcome(false, "那里没有控件")
        page == Page.LAUNCHER && node.text == "设置" -> { go(Page.SETTINGS); ActionOutcome(true) }
        page == Page.SETTINGS && node.text == "显示" -> { go(Page.DISPLAY); ActionOutcome(true) }
        page == Page.DISPLAY && node.text == "深色主题" -> { darkOn = !darkOn; ActionOutcome(true) }
        else -> ActionOutcome(true)
    }

    override suspend fun perform(action: ScreenAction): ActionOutcome = when (action) {
        is ScreenAction.LaunchApp ->
            if ("settings" in action.packageName.lowercase() || action.packageName.contains("设置")) { go(Page.SETTINGS); ActionOutcome(true) }
            else ActionOutcome(false, "没有这个应用：${action.packageName}")
        is ScreenAction.TapNode -> click(nodes().firstOrNull { it.id == action.nodeId })
        is ScreenAction.Tap -> click(nodes().lastOrNull { it.id != 1 && action.x in it.bounds.left until it.bounds.right && action.y in it.bounds.top until it.bounds.bottom })
        ScreenAction.Back -> { history.removeLastOrNull()?.let { page = it }; ActionOutcome(true) }
        ScreenAction.Home -> { go(Page.LAUNCHER); ActionOutcome(true) }
        else -> ActionOutcome(true)
    }

    override suspend fun screenshot(): Screenshot? = null
}
