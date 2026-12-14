package com.konglong.kbot.core.automation

import com.konglong.kbot.core.confirm.ConfirmationDecision
import com.konglong.kbot.core.confirm.ConfirmationGate
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.ScreenController
import com.konglong.kbot.core.session.SessionRuntime
import com.konglong.kbot.core.session.UserTurn
import com.konglong.kbot.core.tool.ToolContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

class InMemoryAutomations : AutomationRepository {
    private val state = MutableStateFlow<Map<String, Automation>>(emptyMap())
    override fun observeAll(): Flow<List<Automation>> = state.map { it.values.sortedByDescending { a -> a.createdAtMillis } }
    override fun observeByBot(botId: String): Flow<List<Automation>> = observeAll().map { l -> l.filter { it.botId == botId } }
    override suspend fun get(id: String) = state.value[id]
    override suspend fun listEnabled() = state.value.values.filter { it.enabled }
    override suspend fun upsert(automation: Automation) { state.value = state.value + (automation.id to automation) }
    override suspend fun delete(id: String) { state.value = state.value - id }
}

class FakeAlarms(override var canScheduleExact: Boolean = true) : AlarmPort {
    val armed = linkedMapOf<String, Long>()
    override fun set(automationId: String, atMillis: Long) { armed[automationId] = atMillis }
    override fun cancel(automationId: String) { armed.remove(automationId) }
}

class FakeRuntime : SessionRuntime {
    val sent = mutableListOf<Pair<String, String>>()
    val busy = mutableSetOf<String>()
    override suspend fun send(sessionId: String, turn: UserTurn): Boolean {
        if (sessionId in busy) return false
        sent += sessionId to turn.text
        return true
    }
    override fun stop(sessionId: String) = Unit
    override fun resolveConfirmation(requestId: String, decision: ConfirmationDecision) = Unit
    override fun displayOf(sessionId: String): DisplayTarget? = null
}

class FakeToolContext(override val sessionId: String = "s-now", override val botId: String = "b1") : ToolContext {
    val asked = mutableListOf<com.konglong.kbot.core.confirm.ConfirmationRequest>()
    var decision = ConfirmationDecision.APPROVED
    override val confirmations = ConfirmationGate { r -> asked += r; decision }
    override suspend fun screen(): ScreenController = error("定时工具不碰屏幕")
}
