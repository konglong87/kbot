package com.konglong.kbot.core.tool

import com.konglong.kbot.core.confirm.ConfirmationGate
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.screen.ScreenController
import kotlinx.serialization.json.JsonObject

/**
 * 工具定义，两家模型共用。
 * [inputSchema] 是 JSON Schema（type=object），直接交给模型。
 * [group] 决定 bot 的工具开关：bot 只拿得到 [com.konglong.kbot.core.bot.BotConfig.enabledToolGroups] 里的组。
 */
data class ToolSpec(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val group: String,
)

/** 已知的工具组。新组在这里加常量，并在 ARCHITECTURE.md 里登记。 */
object ToolGroups {
    /** 读屏、点击、输入、滑动、返回、打开 App、截屏。 */
    const val PHONE = "phone"

    /** 记住、回想、忘掉关于用户的事。 */
    const val MEMORY = "memory"

    /** 读取挂在 bot 上的技能。 */
    const val SKILLS = "skills"

    /** 帮用户定提醒、定时任务。 */
    const val SCHEDULE = "schedule"
}

data class ToolCall(val id: String, val name: String, val input: JsonObject)

/** 工具执行结果。[content] 只放文字和图片。 */
data class ToolResult(
    val content: List<ContentBlock>,
    val isError: Boolean = false,
) {
    fun toBlock(toolUseId: String) = ContentBlock.ToolResult(toolUseId, content, isError)

    companion object {
        fun text(text: String) = ToolResult(listOf(ContentBlock.Text(text)))
        fun error(text: String) = ToolResult(listOf(ContentBlock.Text(text)), isError = true)
    }
}

/** 一次工具调用拿得到的上下文。 */
interface ToolContext {
    val sessionId: String
    val botId: String
    val confirmations: ConfirmationGate

    /**
     * 拿这个 session 要操作的那块屏。第一次调用时向 [com.konglong.kbot.core.screen.DisplayArbiter] 申请占用，
     * 被别的 session 占着时会挂起排队；本轮运行结束时由 session 运行时释放。
     */
    suspend fun screen(): ScreenController
}

interface Tool {
    val spec: ToolSpec

    /** 不要抛异常给智能体循环：可预期的失败返回 [ToolResult.error]；协程取消照常抛出。 */
    suspend fun execute(call: ToolCall, context: ToolContext): ToolResult
}

/** 工具注册表，按名字查找，按组过滤。 */
class ToolRegistry(tools: Iterable<Tool>) {
    private val byName: Map<String, Tool> = tools.associateBy { it.spec.name }.also {
        require(it.size == tools.count()) { "工具名重复" }
    }

    val all: Collection<Tool> get() = byName.values

    operator fun get(name: String): Tool? = byName[name]

    fun forGroups(groups: Set<String>) = ToolRegistry(byName.values.filter { it.spec.group in groups })

    fun specs(): List<ToolSpec> = byName.values.map { it.spec }
}
