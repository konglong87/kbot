package com.konglong.kbot.core.session

import com.konglong.kbot.core.settings.ModelRoute
import com.konglong.kbot.core.model.FallbackModelProvider
import com.konglong.kbot.core.agent.AgentLimits
import com.konglong.kbot.core.agent.AgentListener
import com.konglong.kbot.core.agent.AgentOutcome
import com.konglong.kbot.core.agent.AgentRunInput
import com.konglong.kbot.core.agent.AgentRunner
import com.konglong.kbot.core.confirm.ConfirmationDecision
import com.konglong.kbot.core.confirm.ConfirmationGate
import com.konglong.kbot.core.confirm.ConfirmationRequest
import com.konglong.kbot.core.event.EventBus
import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.metrics.StepTiming
import com.konglong.kbot.core.metrics.StepTimings
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.model.ModelProviderFactory
import com.konglong.kbot.core.model.Role
import com.konglong.kbot.core.repo.BotRepository
import com.konglong.kbot.core.repo.MessageRepository
import com.konglong.kbot.core.repo.SessionQuery
import com.konglong.kbot.core.repo.SessionRepository
import com.konglong.kbot.core.screen.DisplayArbiter
import com.konglong.kbot.core.screen.DisplayLease
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.ScreenController
import com.konglong.kbot.core.screen.ScreenControllerFactory
import com.konglong.kbot.core.screen.VirtualDisplayHandle
import com.konglong.kbot.core.screen.VirtualDisplayHost
import com.konglong.kbot.core.screen.VirtualDisplaySpec
import com.konglong.kbot.core.settings.ModelSettings
import com.konglong.kbot.core.tool.ToolContext
import com.konglong.kbot.core.tool.ToolGroups
import com.konglong.kbot.core.tool.ToolRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * session 运行时：把仓库、智能体循环、状态机、屏幕仲裁串起来。
 *
 * 每个 session 同一时间最多一轮运行；一轮运行就是 [scope] 里的一个 Job，[stop] 取消它。
 * 一轮里所有对 session 状态的写入都发生在这个 Job 的协程上，所以彼此不会交错；
 * 结束时（正常、失败、被停止）统一释放屏幕占用并写最终状态。
 */
class DefaultSessionRuntime(
    private val scope: CoroutineScope,
    private val bots: BotRepository,
    private val sessions: SessionRepository,
    private val messages: MessageRepository,
    private val settings: ModelSettings,
    private val providers: ModelProviderFactory,
    private val agent: AgentRunner,
    private val tools: ToolRegistry,
    private val events: EventBus,
    private val arbiter: DisplayArbiter,
    private val screens: ScreenControllerFactory,
    private val virtualDisplays: VirtualDisplayHost?,
    private val limits: AgentLimits = AgentLimits(),
    /** 往系统提示词里追加上下文（记忆、技能等），按顺序拼接。 */
    private val contributors: List<PromptContributor> = emptyList(),
    private val clock: () -> Long = System::currentTimeMillis,
    /** 每一步和每一轮的用时，只有阶段和毫秒数，没有内容。 */
    private val trace: (String) -> Unit = {},
) : SessionRuntime {
    /** 模型冷却状态跨轮次、跨 session 共享：主模型挂了，下一轮不用再先撞一次。 */
    private val modelCooldowns = java.util.concurrent.ConcurrentHashMap<String, Long>()


    /** 一轮运行的现场。 */
    private class Run(val allowTools: Boolean) {
        var speechSafe = false
        @Volatile var job: Job? = null
        @Volatile var stopRequested = false
        @Volatile var lease: DisplayLease? = null
        @Volatile var step = 0
        @Volatile var maxSteps = 0
        /** 最终状态已经写完，可以接受下一轮了。 */
        @Volatile var settled = false
        val done = CompletableDeferred<Unit>()
    }

    private class PendingConfirmation(val decision: CompletableDeferred<ConfirmationDecision>)

    private val runs = ConcurrentHashMap<String, Run>()
    private val pending = ConcurrentHashMap<String, PendingConfirmation>()
    private val virtualHandles = ConcurrentHashMap<String, VirtualDisplayHandle>()
    private val boundTargets = ConcurrentHashMap<String, DisplayTarget>()
    private val watcherStarted = AtomicBoolean(false)

    /** 进程上次被杀时留下的「运行中」状态，启动后第一时间改成失败。send 会等它做完。 */
    private val recovery: Job = scope.launch { recoverInterrupted() }

    // ---- SessionRuntime ----

    @OptIn(DelicateCoroutinesApi::class)
    override suspend fun send(sessionId: String, turn: UserTurn): Boolean {
        recovery.join()
        val run = Run(turn.allowTools)
        while (true) {
            val existing = runs.putIfAbsent(sessionId, run) ?: break
            if (!existing.settled) return false
            // 上一轮刚写完最终状态，马上就退出了，等一下再接。
            existing.done.await()
            runs.remove(sessionId, existing)
        }
        var launched = false
        try {
            val content = turn.images + listOfNotNull(turn.text.takeIf { it.isNotEmpty() }?.let { ContentBlock.Text(it) })
            if (content.isEmpty()) return false
            val session = sessions.get(sessionId) ?: return false
            // 还没起名的对话，用第一句话当标题。
            if (session.title.isBlank() || session.title == UNTITLED) {
                autoTitle(turn.text)?.let { sessions.rename(sessionId, it) }
            }

            val userMessage = ChatMessage(Role.USER, content)
            messages.append(sessionId, userMessage)
            events.emit(KbotEvent.MessageAppended(sessionId, userMessage))
            touch(sessionId, previewOf(userMessage))
            if (!transition(sessionId, SessionInput.Start)) {
                // 库里残留着「运行中」但其实没人在跑，强制拉回正轨。
                val stale = sessions.get(sessionId) ?: return false
                forceState(sessionId, stale.state, SessionState.RUNNING, null, "开始新一轮")
            }

            // ATOMIC：开出去之后不会在跑起来之前被取消，收尾逻辑一定会执行。
            val job = scope.launch(start = CoroutineStart.ATOMIC) { runTurn(sessionId, run) }
            run.job = job
            job.invokeOnCompletion {
                runs.remove(sessionId, run)
                run.done.complete(Unit)
            }
            if (run.stopRequested) job.cancel()
            launched = true
            return true
        } finally {
            if (!launched) {
                runs.remove(sessionId, run)
                run.done.complete(Unit)
            }
        }
    }

    override fun stop(sessionId: String) {
        val run = runs[sessionId] ?: return
        run.stopRequested = true
        run.job?.cancel()
    }

    override fun resolveConfirmation(requestId: String, decision: ConfirmationDecision) {
        pending[requestId]?.decision?.complete(decision)
    }

    override fun displayOf(sessionId: String): DisplayTarget? = boundTargets[sessionId]

    // ---- 一轮运行 ----

    private suspend fun runTurn(sessionId: String, run: Run) {
        var terminal: SessionInput = SessionInput.Stop
        try {
            terminal = executeTurn(sessionId, run)
        } catch (e: CancellationException) {
            terminal = SessionInput.Stop
            throw e
        } catch (e: Throwable) {
            terminal = SessionInput.Fail(describeError(e))
        } finally {
            withContext(NonCancellable) {
                run.lease?.release()
                run.lease = null
                if (boundTargets[sessionId] == DisplayTarget.Main) boundTargets.remove(sessionId)
                runCatching { finalizeState(sessionId, terminal) }
                run.settled = true
            }
        }
    }

    private suspend fun executeTurn(sessionId: String, run: Run): SessionInput {
        val session = sessions.get(sessionId) ?: return SessionInput.Fail("这个会话已经被删除了")
        val bot = bots.get(session.botId) ?: return SessionInput.Fail("这个 bot 已经被删除了")
        val kind = bot.model.provider
        // bot 自己的模型在前，设置里的备用模型依次在后；没配密钥的那家跳过
        val routes = (listOf(ModelRoute(kind, bot.model.model)) + settings.fallbacks()).distinct()
        val candidates = routes.mapNotNull { route ->
            val config = settings.resolve(route.kind) ?: return@mapNotNull null
            val name = route.model?.takeIf { it.isNotBlank() } ?: config.defaultModel
            FallbackModelProvider.Candidate(providers.create(config), name)
        }.distinctBy { it.provider.kind to it.model }
        if (candidates.isEmpty()) return SessionInput.Fail("还没配置 ${providerDisplayName(kind)} 的 API Key")
        val model = candidates.first().model
        val provider = if (candidates.size == 1) candidates.first().provider else {
            FallbackModelProvider(candidates, coolingUntil = modelCooldowns, clock = clock) { from, to, reason ->
                events.emit(KbotEvent.Progress(sessionId, 0, limits.maxSteps, "「${from.label}」暂时不可用（${reason.message}），改用「${to.label}」"))
            }
        }
        val toolSet = tools.forGroups(if (run.allowTools) bot.enabledToolGroups else emptySet())
        run.speechSafe = toolSet.all.isEmpty()
        val history = repairDanglingToolUses(messages.list(sessionId))
        val basePrompt = SystemPrompts.build(
            bot = bot,
            displayMode = session.displayMode,
            canOperatePhone = toolSet.all.any { it.spec.group == ToolGroups.PHONE },
        )
        suspend fun collect(part: suspend (PromptContributor) -> String?) = contributors.mapNotNull { c ->
            try {
                part(c)?.trim()?.takeIf { it.isNotEmpty() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
        // 每轮都一样的在前，时间和记忆在后：模型服务按开头一致的长度来缓存，中间变一个字，后面就全白存了
        val stable = (listOf(basePrompt.trimEnd()) + collect { it.contributeStable(bot, session) }).joinToString("\n\n") + "\n\n"
        val changing = (listOf(SystemPrompts.now(clock())) + collect { it.contribute(bot, session, history) }).joinToString("\n\n")
        val input = AgentRunInput(
            sessionId = sessionId,
            bot = bot,
            model = model,
            systemPrompt = stable + changing,
            stablePromptLength = stable.length,
            history = history,
            tools = toolSet,
            toolContext = SessionToolContext(sessionId, bot.id, session.displayMode, run),
            limits = limits,
        )
        val listener = TurnListener(sessionId, run)
        val outcome = try {
            agent.run(provider, input, listener)
        } finally {
            if (listener.steps.isNotEmpty()) trace("turn ${StepTimings.summary(listener.steps)}")
        }
        return when (outcome) {
            AgentOutcome.Finished -> SessionInput.Finish
            is AgentOutcome.Stopped -> SessionInput.Fail(outcome.detail)
            is AgentOutcome.Failed -> SessionInput.Fail(describeError(outcome.error))
        }
    }

    private suspend fun finalizeState(sessionId: String, terminal: SessionInput) {
        transition(sessionId, terminal)
    }

    private inner class TurnListener(private val sessionId: String, private val run: Run) : AgentListener {
        val steps = ArrayList<StepTiming>()

        override fun onStepTimed(timing: StepTiming) {
            steps += timing
            trace(timing.line())
        }

        override fun onTextDelta(text: String) {
            events.emit(KbotEvent.TextDelta(sessionId, text, run.speechSafe))
        }

        override suspend fun onMessage(message: ChatMessage) {
            messages.append(sessionId, message)
            events.emit(KbotEvent.MessageAppended(sessionId, message))
            touch(sessionId, previewOf(message))
        }

        override fun onToolStarted(toolUseId: String, name: String, summary: String) {
            events.emit(KbotEvent.ToolStarted(sessionId, toolUseId, name, summary))
        }

        override fun onToolFinished(toolUseId: String, name: String, ok: Boolean, summary: String) {
            events.emit(KbotEvent.ToolFinished(sessionId, toolUseId, name, ok, summary))
        }

        override fun onStep(step: Int, maxSteps: Int) {
            run.step = step
            run.maxSteps = maxSteps
            events.emit(KbotEvent.Progress(sessionId, step, maxSteps, "第 $step 步，共最多 $maxSteps 步"))
        }
    }

    // ---- 工具上下文：屏幕和确认 ----

    private inner class SessionToolContext(
        override val sessionId: String,
        override val botId: String,
        private val mode: DisplayMode,
        private val run: Run,
    ) : ToolContext {
        override val confirmations = ConfirmationGate { request -> askConfirmation(sessionId, request) }

        private val lock = Mutex()
        private var controller: ScreenController? = null

        override suspend fun screen(): ScreenController = lock.withLock {
            controller ?: openScreen().also { controller = it }
        }

        private suspend fun openScreen(): ScreenController {
            val target = when (mode) {
                DisplayMode.MAIN -> DisplayTarget.Main
                DisplayMode.VIRTUAL -> DisplayTarget.Virtual(ensureVirtualDisplay(sessionId).displayId)
            }
            val occupancy = arbiter.occupancy.value[target]
            val holder = occupancy?.holder
            if (holder != null && holder != sessionId) {
                val ahead = occupancy.queue.size + 1
                events.emit(KbotEvent.Progress(sessionId, run.step, run.maxSteps, "屏幕正在被别的任务使用，排队等待中（前面还有 $ahead 个任务）"))
            }
            run.lease = arbiter.acquire(target, sessionId)
            boundTargets[sessionId] = target
            return screens.create(target)
        }
    }

    private suspend fun askConfirmation(sessionId: String, request: ConfirmationRequest): ConfirmationDecision {
        val waiter = CompletableDeferred<ConfirmationDecision>()
        pending[request.id] = PendingConfirmation(waiter)
        try {
            transition(sessionId, SessionInput.NeedConfirmation)
            events.emit(KbotEvent.ConfirmationRequested(request))
            val decision = waiter.await()
            transition(sessionId, SessionInput.ConfirmationResolved)
            events.emit(KbotEvent.ConfirmationResolved(sessionId, request.id, decision == ConfirmationDecision.APPROVED))
            return decision
        } finally {
            pending.remove(request.id)
        }
    }

    // ---- 虚拟屏 ----

    private suspend fun ensureVirtualDisplay(sessionId: String): VirtualDisplayHandle {
        virtualHandles[sessionId]?.let { return it }
        val host = virtualDisplays ?: throw ScreenUnavailableException(
            "这台设备现在没有后台虚拟屏的能力（需要先完成无线调试配对），所以无法在后台操作手机。可以让用户把这个会话改成主屏模式。",
        )
        if (!host.isAvailable()) {
            throw ScreenUnavailableException("后台虚拟屏暂时不可用：无线调试还没有连接。请用户先连接无线调试，或者把这个会话改成主屏模式。")
        }
        val handle = try {
            host.create(VirtualDisplaySpec(name = "kbot-${sessionId.take(8)}"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ScreenUnavailableException("创建后台虚拟屏失败：${e.message ?: e.javaClass.simpleName}")
        }
        virtualHandles[sessionId] = handle
        boundTargets[sessionId] = DisplayTarget.Virtual(handle.displayId)
        startDeletionWatcher()
        return handle
    }

    /** 虚拟屏在 session 被删除前一直保留；有了第一块虚拟屏之后才开始盯着 session 列表。 */
    private fun startDeletionWatcher() {
        if (!watcherStarted.compareAndSet(false, true)) return
        scope.launch {
            sessions.observe(SessionQuery(includeArchived = true)).collect { list ->
                val alive = list.mapTo(HashSet()) { it.id }
                virtualHandles.keys.filter { it !in alive }.forEach { gone ->
                    scope.launch { releaseVirtualDisplay(gone) }
                }
            }
        }
    }

    private suspend fun releaseVirtualDisplay(sessionId: String) {
        val run = runs[sessionId]
        if (run != null) {
            run.job?.cancel()
            run.done.await()
        }
        val handle = virtualHandles.remove(sessionId) ?: return
        boundTargets.remove(sessionId)
        runCatching { virtualDisplays?.release(handle.displayId) }
    }

    // ---- 状态与落库 ----

    private suspend fun recoverInterrupted() {
        try {
            val all = sessions.observe(SessionQuery(includeArchived = true)).first()
            for (s in all) {
                if (s.state.isActive && runs[s.id] == null) {
                    forceState(s.id, s.state, SessionState.FAILED, "应用重启，上次运行中断", "应用重启")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 恢复失败不应该挡住正常使用。
        }
    }

    private suspend fun transition(sessionId: String, input: SessionInput): Boolean {
        val session = sessions.get(sessionId) ?: return false
        val next = SessionStateMachine.next(session.state, input) ?: return false
        val error = (input as? SessionInput.Fail)?.reason
        sessions.setState(sessionId, next, error)
        events.emit(KbotEvent.StateChanged(sessionId, session.state, next, error))
        return true
    }

    private suspend fun forceState(sessionId: String, from: SessionState, to: SessionState, error: String?, reason: String) {
        sessions.setState(sessionId, to, error)
        events.emit(KbotEvent.StateChanged(sessionId, from, to, reason))
    }

    /** 读最新的 session 再改，尽量不覆盖用户同时做的重命名、置顶。 */
    private suspend fun touch(sessionId: String, preview: String?) {
        val s = sessions.get(sessionId) ?: return
        sessions.update(s.copy(updatedAtMillis = clock(), lastPreview = preview ?: s.lastPreview))
    }

    private fun previewOf(message: ChatMessage): String? {
        val text = message.text.trim().replace(Regex("\\s+"), " ")
        if (text.isNotEmpty()) return text.take(80)
        return if (message.content.any { it is ContentBlock.Image }) "[图片]" else null
    }

    private fun autoTitle(text: String): String? {
        val line = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
        return if (line.length <= TITLE_MAX) line else line.take(TITLE_MAX) + "…"
    }

    private companion object {
        /** 新建 session 时的默认标题，和 session 列表页保持一致。 */
        const val UNTITLED = "新对话"
        const val TITLE_MAX = 18
    }
}
