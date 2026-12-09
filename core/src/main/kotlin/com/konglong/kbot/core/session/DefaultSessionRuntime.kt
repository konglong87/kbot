package com.konglong.kbot.core.session

import com.konglong.kbot.core.agent.AgentLimits
import com.konglong.kbot.core.agent.AgentRunner
import com.konglong.kbot.core.confirm.ConfirmationDecision
import com.konglong.kbot.core.event.EventBus
import com.konglong.kbot.core.model.ModelProviderFactory
import com.konglong.kbot.core.repo.BotRepository
import com.konglong.kbot.core.repo.MessageRepository
import com.konglong.kbot.core.repo.SessionRepository
import com.konglong.kbot.core.screen.DisplayArbiter
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.ScreenControllerFactory
import com.konglong.kbot.core.screen.VirtualDisplayHost
import com.konglong.kbot.core.settings.ModelSettings
import com.konglong.kbot.core.tool.ToolRegistry
import kotlinx.coroutines.CoroutineScope

/** W1 实现。构造函数签名由 :app 的 AppContainer 使用，改动需经技术负责人。 */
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
    private val clock: () -> Long = System::currentTimeMillis,
) : SessionRuntime {
    override suspend fun send(sessionId: String, turn: UserTurn): Boolean = TODO("W1 实现")
    override fun stop(sessionId: String): Unit = TODO("W1 实现")
    override fun resolveConfirmation(requestId: String, decision: ConfirmationDecision): Unit = TODO("W1 实现")
    override fun displayOf(sessionId: String): DisplayTarget? = TODO("W1 实现")
}
