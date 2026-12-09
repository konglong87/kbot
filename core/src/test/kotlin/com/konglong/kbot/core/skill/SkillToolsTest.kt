package com.konglong.kbot.core.skill

import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.confirm.ConfirmationDecision
import com.konglong.kbot.core.confirm.ConfirmationGate
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.screen.ScreenController
import com.konglong.kbot.core.session.Session
import com.konglong.kbot.core.testsupport.InMemoryBots
import com.konglong.kbot.core.tool.Tool
import com.konglong.kbot.core.tool.ToolCall
import com.konglong.kbot.core.tool.ToolContext
import com.konglong.kbot.core.tool.ToolGroups
import com.konglong.kbot.core.tool.ToolResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal class InMemorySkills(vararg initial: Skill) : SkillRepository {
    private val state = MutableStateFlow(initial.associateBy { it.id })
    override fun observeAll(): Flow<List<Skill>> = state.map { it.values.toList() }
    override suspend fun get(id: String) = state.value[id]
    override suspend fun getAll(ids: Collection<String>) = ids.mapNotNull { state.value[it] }
    override suspend fun upsert(skill: Skill) { state.value = state.value + (skill.id to skill) }
    override suspend fun delete(id: String) { state.value = state.value - id }
}

internal fun skill(id: String, name: String, description: String = "简介", body: String = "正文") =
    Skill(id, name, description, body, createdAtMillis = 0, updatedAtMillis = 0)

internal fun botWith(id: String = "b1", skills: Set<String> = emptySet(), groups: Set<String> = setOf(ToolGroups.SKILLS)) =
    BotConfig(id, "bot", Avatar.Emoji("🙂", 0), "persona", enabledToolGroups = groups, skillIds = skills, createdAtMillis = 0, updatedAtMillis = 0)

private class Ctx(override val botId: String) : ToolContext {
    override val sessionId = "s1"
    override val confirmations = ConfirmationGate { ConfirmationDecision.APPROVED }
    override suspend fun screen(): ScreenController = error("技能工具不该碰屏幕")
}

class SkillToolsTest {
    private val s1 = skill("s1", "查电池", "看电池健康", "第一步：打开设置\n第二步：找电池")
    private val s2 = skill("s2", "整理待办", "拆成清单")
    private val s3 = skill("s3", "没挂的技能", body = "不该被读到")

    private suspend fun setup(attached: Set<String>): Pair<Map<String, Tool>, InMemoryBots> {
        val bots = InMemoryBots().also { it.upsert(botWith("b1", attached)) }
        val tools = SkillTools.create(InMemorySkills(s1, s2, s3), bots).associateBy { it.spec.name }
        return tools to bots
    }

    private fun input(name: String? = null) = if (name == null) JsonObject(emptyMap()) else buildJsonObject { put("skill", name) }
    private fun text(r: ToolResult) = (r.content.first() as ContentBlock.Text).text
    private suspend fun Tool.run(botId: String = "b1", input: JsonObject = JsonObject(emptyMap())) = execute(ToolCall("t", spec.name, input), Ctx(botId))

    @Test
    fun `两个工具都在技能组，参数结构合规`() = runTest {
        val (tools, _) = setup(emptySet())
        assertEquals(setOf("read_skill", "list_my_skills"), tools.keys)
        tools.values.forEach {
            assertEquals(ToolGroups.SKILLS, it.spec.group)
            assertEquals(JsonPrimitive("object"), it.spec.inputSchema["type"])
            assertTrue(it.spec.description.isNotBlank())
        }
    }

    @Test
    fun `按名字读全文`() = runTest {
        val (tools, _) = setup(setOf("s1", "s2"))
        val r = tools.getValue("read_skill").run(input = input("查电池"))
        assertFalse(r.isError)
        assertTrue(text(r).contains("第二步：找电池"))
        assertTrue(text(r).startsWith("# 查电池"))
    }

    @Test
    fun `按 id 读，名字忽略大小写`() = runTest {
        val bots = InMemoryBots().also { it.upsert(botWith("b1", setOf("a"))) }
        val tools = SkillTools.create(InMemorySkills(skill("a", "Daily Plan", body = "内容A")), bots).associateBy { it.spec.name }
        assertTrue(text(tools.getValue("read_skill").run(input = input("a"))).contains("内容A"))
        assertTrue(text(tools.getValue("read_skill").run(input = input("daily plan"))).contains("内容A"))
    }

    @Test
    fun `没挂在这个 bot 上的技能读不到，并列出能读的`() = runTest {
        val (tools, _) = setup(setOf("s1"))
        val r = tools.getValue("read_skill").run(input = input("没挂的技能"))
        assertTrue(r.isError)
        assertFalse(text(r).contains("不该被读到"))
        assertTrue(text(r).contains("查电池"))
        // 用 id 也一样
        assertTrue(tools.getValue("read_skill").run(input = input("s3")).isError)
    }

    @Test
    fun `一个技能都没挂`() = runTest {
        val (tools, _) = setup(emptySet())
        assertTrue(tools.getValue("read_skill").run(input = input("查电池")).isError)
        val listed = tools.getValue("list_my_skills").run()
        assertFalse(listed.isError)
        assertTrue(text(listed).contains("没有"))
    }

    @Test
    fun `缺参数、bot 不存在、挂着的技能已被删掉`() = runTest {
        val (tools, _) = setup(setOf("s1", "gone"))
        assertTrue(tools.getValue("read_skill").run(input = input()).isError)
        assertTrue(tools.getValue("read_skill").run(input = input("  ")).isError)
        assertTrue(tools.getValue("read_skill").run(botId = "nope", input = input("查电池")).isError)
        assertTrue(tools.getValue("list_my_skills").run(botId = "nope").isError)
        assertEquals(1, text(tools.getValue("list_my_skills").run()).lines().size)
    }

    @Test
    fun `列出技能只含挂着的，带简介`() = runTest {
        val (tools, _) = setup(setOf("s1", "s2"))
        val t = text(tools.getValue("list_my_skills").run())
        assertTrue(t.contains("查电池：看电池健康"))
        assertTrue(t.contains("整理待办"))
        assertFalse(t.contains("没挂的技能"))
    }
}

class SkillPromptContributorTest {
    private val session = Session("s", "b1", "t", createdAtMillis = 0, updatedAtMillis = 0)
    private val repo = InMemorySkills(
        skill("s1", "查电池", "看电池健康"),
        skill("s2", "整理待办", "拆成\n清单", body = "这段全文不该进提示词"),
    )

    @Test
    fun `没挂技能返回 null`() = runTest {
        assertNull(SkillPromptContributor(repo).contribute(botWith(skills = emptySet()), session, emptyList()))
    }

    @Test
    fun `挂了技能列出名字和一行简介，并说明用工具读全文`() = runTest {
        val out = assertNotNull(SkillPromptContributor(repo).contribute(botWith(skills = setOf("s1", "s2")), session, emptyList()))
        assertTrue(out.contains("- 查电池：看电池健康"))
        assertTrue(out.contains("- 整理待办：拆成 清单"))
        assertTrue(out.contains(SkillTools.READ_SKILL))
        assertFalse(out.contains("这段全文不该进提示词"))
    }

    @Test
    fun `没打开技能工具组时不提技能，免得模型去调不存在的工具`() = runTest {
        assertNull(SkillPromptContributor(repo).contribute(botWith(skills = setOf("s1"), groups = emptySet()), session, emptyList()))
    }

    @Test
    fun `挂着的技能都已被删掉返回 null`() = runTest {
        assertNull(SkillPromptContributor(repo).contribute(botWith(skills = setOf("gone")), session, emptyList()))
    }
}
