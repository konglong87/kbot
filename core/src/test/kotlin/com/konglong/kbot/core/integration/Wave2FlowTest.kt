package com.konglong.kbot.core.integration

import com.konglong.kbot.core.agent.DefaultAgentRunner
import com.konglong.kbot.core.automation.Automation
import com.konglong.kbot.core.automation.AutomationScheduler
import com.konglong.kbot.core.automation.InMemoryAutomations
import com.konglong.kbot.core.automation.ScheduleTools
import com.konglong.kbot.core.automation.Trigger
import com.konglong.kbot.core.event.FlowEventBus
import com.konglong.kbot.core.memory.FakeMemoryRepository
import com.konglong.kbot.core.memory.MemoryPromptContributor
import com.konglong.kbot.core.memory.MemoryTools
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.model.ModelProvider
import com.konglong.kbot.core.model.ModelProviderFactory
import com.konglong.kbot.core.model.ModelRequest
import com.konglong.kbot.core.model.ProviderConfig
import com.konglong.kbot.core.model.ProviderKind
import com.konglong.kbot.core.screen.FifoDisplayArbiter
import com.konglong.kbot.core.session.DefaultSessionRuntime
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.core.session.UserTurn
import com.konglong.kbot.core.skill.InMemorySkills
import com.konglong.kbot.core.skill.SkillPromptContributor
import com.konglong.kbot.core.skill.SkillTools
import com.konglong.kbot.core.skill.skill
import com.konglong.kbot.core.testsupport.FakeScreenFactory
import com.konglong.kbot.core.testsupport.FakeSettings
import com.konglong.kbot.core.testsupport.FunctionProvider
import com.konglong.kbot.core.testsupport.InMemoryBots
import com.konglong.kbot.core.testsupport.InMemoryMessages
import com.konglong.kbot.core.testsupport.InMemorySessions
import com.konglong.kbot.core.testsupport.reply
import com.konglong.kbot.core.testsupport.testBot
import com.konglong.kbot.core.testsupport.toolUse
import com.konglong.kbot.core.tool.ToolGroups
import com.konglong.kbot.core.tool.ToolRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 第二波的主链路在 JVM 上串起来跑：真实的 session 运行时 + 智能体循环 + 记忆、技能、定时三组工具 + 两个提示词注入，
 * 只有模型是脚本化的假模型、仓库是内存实现。
 */
class Wave2FlowTest {
    private val bots = InMemoryBots()
    private val sessions = InMemorySessions()
    private val messages = InMemoryMessages()
    private val memories = FakeMemoryRepository()
    private val skills = InMemorySkills(skill("k1", "整理待办", "把一段话整理成待办清单", "第一步：找出所有动词短语。"))
    private val automations = InMemoryAutomations()
    private val scheduled = mutableListOf<Automation>()
    private val scheduler = object : AutomationScheduler {
        override suspend fun reschedule(automation: Automation): Long? { scheduled += automation; return 42L }
        override suspend fun cancel(automationId: String) = Unit
    }
    private var model: ModelProvider = FunctionProvider { reply("好") }

    private val bus = FlowEventBus(1024)

    private fun runtime(scope: kotlinx.coroutines.CoroutineScope): DefaultSessionRuntime = DefaultSessionRuntime(
        scope = scope,
        bots = bots, sessions = sessions, messages = messages,
        settings = FakeSettings(mutableMapOf(ProviderKind.FAKE to ProviderConfig(ProviderKind.FAKE, "", null, "fake"))),
        providers = ModelProviderFactory { model },
        agent = DefaultAgentRunner(sleep = {}),
        tools = ToolRegistry(MemoryTools.create(memories) + SkillTools.create(skills, bots) + ScheduleTools.create(automations, scheduler)),
        events = bus,
        arbiter = FifoDisplayArbiter(),
        screens = FakeScreenFactory(),
        virtualDisplays = null,
        contributors = listOf(MemoryPromptContributor(memories), SkillPromptContributor(skills)),
    ).also { rt ->
        // 定时任务创建要先问用户：测试里替用户点同意。
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            bus.events.collect { e ->
                if (e is com.konglong.kbot.core.event.KbotEvent.ConfirmationRequested) {
                    rt.resolveConfirmation(e.request.id, com.konglong.kbot.core.confirm.ConfirmationDecision.APPROVED)
                }
            }
        }
    }

    private suspend fun awaitDone(id: String) {
        withTimeout(10_000) { sessions.observe(id).first { it?.state == SessionState.COMPLETED || it?.state == SessionState.FAILED } }
        assertEquals(SessionState.COMPLETED, sessions.get(id)!!.state, sessions.get(id)!!.lastError)
    }

    @Test
    fun `记住偏好、读技能、定每日提醒，下一个对话的提示词里带上记忆和技能`() = runTest {
        val bot = testBot(groups = setOf(ToolGroups.MEMORY, ToolGroups.SKILLS, ToolGroups.SCHEDULE)).copy(skillIds = setOf("k1"))
        bots.upsert(bot)
        val rt = runtime(backgroundScope)

        // 第一轮：模型一次调三个工具，再收尾
        var calls = 0
        val toolResults = mutableListOf<ContentBlock.ToolResult>()
        model = FunctionProvider { req: ModelRequest ->
            calls++
            if (calls == 1) {
                reply(
                    "好的，我记下了。",
                    listOf(
                        toolUse("t1", "memory_save", "content" to "用户不吃香菜"),
                        toolUse("t2", "read_skill", "skill" to "整理待办"),
                        toolUse("t3", "schedule_create", "title" to "吃药提醒", "prompt" to "提醒用户吃药", "when" to "daily", "time" to "08:00"),
                    ),
                )
            } else {
                toolResults += req.messages.last().content.filterIsInstance<ContentBlock.ToolResult>()
                reply("都办好了。")
            }
        }
        val s1 = sessions.create(bot.id, "新对话")
        assertTrue(rt.send(s1.id, UserTurn("我不吃香菜，记住。每天早上 8 点提醒我吃药。")))
        awaitDone(s1.id)

        assertEquals(3, toolResults.size)
        assertTrue(toolResults.none { it.isError }, toolResults.toString())
        assertTrue(memories.search(bot.id, "香菜").any { "香菜" in it.content })
        val created = automations.listEnabled().single()
        assertEquals(Trigger.Daily(8, 0), created.trigger)
        assertEquals(bot.id, created.botId)
        assertTrue(scheduled.isNotEmpty(), "创建后要交给排期")
        val skillText = toolResults.first { it.toolUseId == "t2" }.content.filterIsInstance<ContentBlock.Text>().joinToString { it.text }
        assertTrue("找出所有动词短语" in skillText, skillText)
        // 第一轮还没有对话标题以外的名字：标题由第一句话生成
        assertTrue(sessions.get(s1.id)!!.title.startsWith("我不吃香菜"))

        // 第二轮：换一个新对话，系统提示词里应该带着记忆和技能
        var system = ""
        model = FunctionProvider { req -> system = req.system; reply("记得，你不吃香菜。") }
        val s2 = sessions.create(bot.id, "新对话")
        assertTrue(rt.send(s2.id, UserTurn("推荐个午饭")))
        awaitDone(s2.id)
        assertTrue("不吃香菜" in system, "提示词里没有记忆：\n$system")
        assertTrue("整理待办" in system, "提示词里没有技能：\n$system")
    }

    @Test
    fun `没打开记忆和技能的 bot 拿不到这些工具，提示词里也没有`() = runTest {
        val bot = testBot(groups = emptySet())
        bots.upsert(bot)
        memories.upsert(com.konglong.kbot.core.memory.MemoryItem("m1", bot.id, "用户住杭州", pinned = true, createdAtMillis = 1, updatedAtMillis = 1))
        val rt = runtime(backgroundScope)
        var request: ModelRequest? = null
        model = FunctionProvider { req -> request = req; reply("你好") }
        val s = sessions.create(bot.id, "新对话")
        assertTrue(rt.send(s.id, UserTurn("你好")))
        awaitDone(s.id)
        assertTrue(request!!.tools.isEmpty())
        assertTrue("整理待办" !in request!!.system)
        assertTrue("用户住杭州" !in request!!.system, "没打开记忆组也注入了记忆")
    }
}
