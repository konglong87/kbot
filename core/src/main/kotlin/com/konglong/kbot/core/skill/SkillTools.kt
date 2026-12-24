package com.konglong.kbot.core.skill

import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.repo.BotRepository
import com.konglong.kbot.core.session.PromptContributor
import com.konglong.kbot.core.session.Session
import com.konglong.kbot.core.tool.Tool
import com.konglong.kbot.core.tool.ToolCall
import com.konglong.kbot.core.tool.ToolContext
import com.konglong.kbot.core.tool.ToolGroups
import com.konglong.kbot.core.tool.ToolResult
import com.konglong.kbot.core.tool.ToolSpec
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.coroutines.cancellation.CancellationException

/** 技能工具：列出和读取挂在当前 bot 上的技能，组名 [ToolGroups.SKILLS]。 */
object SkillTools {
    const val READ_SKILL = "read_skill"
    const val LIST_SKILLS = "list_my_skills"

    fun create(repo: SkillRepository, bots: BotRepository): List<Tool> = listOf(ReadSkillTool(repo, bots), ListSkillsTool(repo, bots))
}

/** 取这个 bot 挂着、且库里还存在的技能。bot 不存在时返回 null。 */
private suspend fun attachedSkills(repo: SkillRepository, bots: BotRepository, botId: String): List<Skill>? {
    val bot = bots.get(botId) ?: return null
    return repo.getAll(bot.skillIds)
}

private fun emptyObjectSchema() = buildJsonObject {
    put("type", "object")
    putJsonObject("properties") {}
    putJsonArray("required") {}
}

private class ListSkillsTool(private val repo: SkillRepository, private val bots: BotRepository) : Tool {
    override val spec = ToolSpec(
        name = SkillTools.LIST_SKILLS,
        description = "列出你现在会的技能（名字和一句话简介）。想不起来有哪些技能时用它。",
        inputSchema = emptyObjectSchema(),
        group = ToolGroups.SKILLS,
    )

    override suspend fun execute(call: ToolCall, context: ToolContext): ToolResult = guarded("查技能") {
        val skills = attachedSkills(repo, bots, context.botId)
        when {
            skills == null -> ToolResult.error("找不到当前的 bot，没法查技能。")
            skills.isEmpty() -> ToolResult.text("你现在没有挂任何技能。")
            else -> ToolResult.text(skills.joinToString("\n") { "- ${it.name}：${it.description.oneLine()}" })
        }
    }
}

private class ReadSkillTool(private val repo: SkillRepository, private val bots: BotRepository) : Tool {
    override val spec = ToolSpec(
        name = SkillTools.READ_SKILL,
        description = "读取一个技能的完整做法。参数是技能的名字（或 id），只能读你已经会的技能。读完后照着里面的步骤做。",
        inputSchema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("skill") {
                    put("type", "string")
                    put("description", "技能的名字或 id")
                }
            }
            putJsonArray("required") { add(JsonPrimitive("skill")) }
        },
        group = ToolGroups.SKILLS,
    )

    override suspend fun execute(call: ToolCall, context: ToolContext): ToolResult = guarded("读技能") {
        val query = (call.input["skill"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
        val skills = attachedSkills(repo, bots, context.botId)
        val hit = skills?.firstOrNull { it.id == query } ?: skills?.firstOrNull { it.name.equals(query, ignoreCase = true) }
        when {
            query.isEmpty() -> ToolResult.error("请告诉我要读哪个技能（参数 skill：名字或 id）。")
            skills == null -> ToolResult.error("找不到当前的 bot，没法读技能。")
            hit != null -> ToolResult.text("# ${hit.name}\n\n${hit.instructions}")
            skills.isEmpty() -> ToolResult.error("你现在没有挂任何技能。")
            else -> ToolResult.error("你没有叫「$query」的技能。你会的技能有：${skills.joinToString("、") { it.name }}")
        }
    }
}

/** 可预期的失败已经由调用方返回 error；这里兜住仓库抛的意外，协程取消照常往外抛。 */
private suspend fun guarded(what: String, block: suspend () -> ToolResult): ToolResult = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    ToolResult.error("${what}失败：${e.message ?: e::class.simpleName}")
}

private fun String.oneLine() = trim().replace(Regex("\\s+"), " ")

/**
 * 把 bot 挂着的技能（名字 + 简介）拼进系统提示词，并告诉模型什么时候该去读全文。
 * bot 没挂技能、或没打开技能工具组（读不了全文）时返回 null。
 */
class SkillPromptContributor(private val repo: SkillRepository) : PromptContributor {
    override suspend fun contribute(bot: BotConfig, session: Session, history: List<ChatMessage>): String? = null

    override suspend fun contributeStable(bot: BotConfig, session: Session): String? {
        if (bot.skillIds.isEmpty() || ToolGroups.SKILLS !in bot.enabledToolGroups) return null
        val skills = repo.getAll(bot.skillIds)
        if (skills.isEmpty()) return null
        return buildString {
            appendLine("## 你会的技能")
            appendLine("下面是你掌握的做事方法，这里只写了名字和简介。")
            appendLine("当用户要办的事和某个技能对得上，先调用 ${SkillTools.READ_SKILL} 读出它的完整步骤，再照着做；用不上就别读。")
            appendLine()
            skills.forEach { appendLine("- ${it.name}：${it.description.oneLine()}") }
        }.trimEnd()
    }
}
