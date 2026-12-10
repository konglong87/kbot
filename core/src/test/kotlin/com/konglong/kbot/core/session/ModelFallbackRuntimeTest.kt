package com.konglong.kbot.core.session

import com.konglong.kbot.core.agent.DefaultAgentRunner
import com.konglong.kbot.core.event.FlowEventBus
import com.konglong.kbot.core.model.ModelException
import com.konglong.kbot.core.model.ModelProviderFactory
import com.konglong.kbot.core.model.ProviderConfig
import com.konglong.kbot.core.model.ProviderKind
import com.konglong.kbot.core.screen.FifoDisplayArbiter
import com.konglong.kbot.core.settings.ModelRoute
import com.konglong.kbot.core.testsupport.FakeScreenFactory
import com.konglong.kbot.core.testsupport.FakeSettings
import com.konglong.kbot.core.testsupport.FunctionProvider
import com.konglong.kbot.core.testsupport.InMemoryBots
import com.konglong.kbot.core.testsupport.InMemoryMessages
import com.konglong.kbot.core.testsupport.InMemorySessions
import com.konglong.kbot.core.testsupport.failWith
import com.konglong.kbot.core.testsupport.reply
import com.konglong.kbot.core.testsupport.testBot
import com.konglong.kbot.core.tool.ToolRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals

class ModelFallbackRuntimeTest {
    @Test
    fun `bot 的模型不可用时自动换设置里的备用模型，这一轮照样完成`() = runTest {
        val bots = InMemoryBots()
        val sessions = InMemorySessions()
        val messages = InMemoryMessages()
        val asked = mutableListOf<String>()
        val provider = FunctionProvider { req ->
            asked += req.model
            if (req.model == "glm-5.3") failWith(ModelException.Kind.RATE_LIMIT) else reply("备用模型回答")
        }
        val settings = FakeSettings(
            mutableMapOf(ProviderKind.OPENAI_COMPATIBLE to ProviderConfig(ProviderKind.OPENAI_COMPATIBLE, "k", "http://x/v1", "glm-5.3")),
            fallbackRoutes = listOf(ModelRoute(ProviderKind.OPENAI_COMPATIBLE, "deepseek-flash")),
        )
        val rt = DefaultSessionRuntime(
            scope = backgroundScope, bots = bots, sessions = sessions, messages = messages, settings = settings,
            providers = ModelProviderFactory { provider }, agent = DefaultAgentRunner(sleep = {}), tools = ToolRegistry(emptyList()),
            events = FlowEventBus(), arbiter = FifoDisplayArbiter(), screens = FakeScreenFactory(), virtualDisplays = null,
        )
        bots.upsert(testBot(provider = ProviderKind.OPENAI_COMPATIBLE, groups = emptySet()))
        val s = sessions.create("b1", "新对话")
        rt.send(s.id, UserTurn("你好"))
        withTimeout(10_000) { sessions.observe(s.id).first { it?.state == SessionState.COMPLETED || it?.state == SessionState.FAILED } }
        assertEquals(SessionState.COMPLETED, sessions.get(s.id)!!.state, sessions.get(s.id)!!.lastError)
        assertEquals(listOf("glm-5.3", "deepseek-flash"), asked)
        assertEquals("备用模型回答", messages.list(s.id).last().text)
    }
}
