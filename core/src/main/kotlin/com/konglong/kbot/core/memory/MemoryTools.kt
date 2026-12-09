package com.konglong.kbot.core.memory

import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.Role
import com.konglong.kbot.core.session.PromptContributor
import com.konglong.kbot.core.session.Session
import com.konglong.kbot.core.tool.Tool
import com.konglong.kbot.core.tool.ToolCall
import com.konglong.kbot.core.tool.ToolContext
import com.konglong.kbot.core.tool.ToolGroups
import com.konglong.kbot.core.tool.ToolResult
import com.konglong.kbot.core.tool.ToolSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.UUID

/** 记住 / 回想 / 忘掉三个工具，组名 [ToolGroups.MEMORY]。记忆属于 [ToolContext.botId] 对应的 bot。 */
object MemoryTools {
    const val SAVE = "memory_save"
    const val SEARCH = "memory_search"
    const val FORGET = "memory_forget"

    internal const val MAX_CONTENT = 300
    internal const val MAX_TAGS = 5
    private const val MAX_TAG_LENGTH = 20
    private const val DUPLICATE_THRESHOLD = 0.6
    private const val DEFAULT_RECALL = 8
    private const val MAX_RECALL = 20

    fun create(repo: MemoryRepository, clock: () -> Long = System::currentTimeMillis): List<Tool> =
        listOf(SaveTool(repo, clock), SearchTool(repo, clock), ForgetTool(repo))

    private val sensitiveWords = listOf("密码", "验证码", "口令", "cvv", "password", "passcode", "银行卡号", "支付密码")
    private val longDigits = Regex("\\d{12,}")

    /** 一眼能认出的敏感内容：提示词里已经告诉模型别记，这里再兜一层。 */
    internal fun looksSensitive(text: String): Boolean {
        val lower = text.lowercase()
        if (sensitiveWords.any { lower.contains(it) }) return true
        return longDigits.containsMatchIn(lower.replace(Regex("[\\s-]"), ""))
    }

    internal fun cleanTags(raw: List<String>): List<String> = raw
        .map { it.replace(',', ' ').replace('，', ' ').trim().take(MAX_TAG_LENGTH) }
        .filter { it.isNotEmpty() }
        .distinct()
        .take(MAX_TAGS)

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.tagList(): List<String> = when (val v: JsonElement? = this["tags"]) {
        is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        is JsonPrimitive -> v.contentOrNull.orEmpty().split(',', '，', '、')
        else -> emptyList()
    }

    private fun describe(item: MemoryItem): String {
        val tags = if (item.tags.isEmpty()) "" else "（标签：${item.tags.joinToString("、")}）"
        return "[${item.id}] ${item.content}$tags"
    }

    private class SaveTool(private val repo: MemoryRepository, private val clock: () -> Long) : Tool {
        override val spec = ToolSpec(
            name = SAVE,
            description = "把关于用户的一件事记进长期记忆，以后的对话还能想起来。" +
                "只记用户明确说出的、会长期有用的偏好、事实、身份信息或长期安排；一条只写一件事，写成完整的短句，比如「用户不吃香菜」。" +
                "一次性的事、临时的想法不要记；密码、验证码、银行卡号等敏感信息绝对不要记。" +
                "如果和已有的某条记忆几乎一样，会直接更新那一条而不是重复添加。",
            inputSchema = buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("content") {
                        put("type", "string")
                        put("description", "要记住的内容，一件事一句话，不超过 $MAX_CONTENT 字")
                    }
                    putJsonObject("tags") {
                        put("type", "string")
                        put("description", "可选。用逗号隔开的几个简短标签，比如「饮食,偏好」，方便以后查找")
                    }
                }
                putJsonArray("required") { add(JsonPrimitive("content")) }
            },
            group = ToolGroups.MEMORY,
        )

        override suspend fun execute(call: ToolCall, context: ToolContext): ToolResult {
            val content = call.input.string("content")?.trim().orEmpty()
            if (content.isEmpty()) return ToolResult.error("没有内容可记，请给出要记住的那句话。")
            if (content.length > MAX_CONTENT) return ToolResult.error("这条太长了（超过 $MAX_CONTENT 字），请拆成几件事分别记。")
            if (looksSensitive(content)) return ToolResult.error("这像是密码、验证码或银行卡号一类的敏感信息，不能记。")

            val now = clock()
            val tags = cleanTags(call.input.tagList())
            val twin = repo.search(context.botId, content, limit = 10)
                .map { it to MemoryText.similarity(content, it.content) }
                .filter { it.second >= DUPLICATE_THRESHOLD }
                .maxByOrNull { it.second }
                ?.first

            if (twin != null) {
                val keepOld = MemoryText.normalize(twin.content).contains(MemoryText.normalize(content))
                val updated = twin.copy(
                    content = if (keepOld) twin.content else content,
                    tags = cleanTags(twin.tags + tags),
                    updatedAtMillis = now,
                )
                repo.upsert(updated)
                return ToolResult.text("这件事之前记过，已更新那一条：${describe(updated)}")
            }

            val item = MemoryItem(
                id = newId(),
                botId = context.botId,
                content = content,
                tags = tags,
                createdAtMillis = now,
                updatedAtMillis = now,
            )
            repo.upsert(item)
            return ToolResult.text("已记住：${describe(item)}")
        }

        private suspend fun newId(): String {
            repeat(5) {
                val id = UUID.randomUUID().toString().take(8)
                if (repo.get(id) == null) return id
            }
            return UUID.randomUUID().toString()
        }
    }

    private class SearchTool(private val repo: MemoryRepository, private val clock: () -> Long) : Tool {
        override val spec = ToolSpec(
            name = SEARCH,
            description = "按关键词回想以前记住的关于用户的事，返回每条的编号和内容。" +
                "想不起细节、或者要确认某件事记过没有时用；关键词留空则返回最近记的几条。",
            inputSchema = buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("query") {
                        put("type", "string")
                        put("description", "关键词或一句话描述，可以留空")
                    }
                    putJsonObject("limit") {
                        put("type", "integer")
                        put("description", "最多返回几条，默认 $DEFAULT_RECALL，最多 $MAX_RECALL")
                    }
                }
            },
            group = ToolGroups.MEMORY,
        )

        override suspend fun execute(call: ToolCall, context: ToolContext): ToolResult {
            val query = call.input.string("query")?.trim().orEmpty()
            val limit = ((call.input["limit"] as? JsonPrimitive)?.intOrNull ?: DEFAULT_RECALL).coerceIn(1, MAX_RECALL)
            val found = repo.search(context.botId, query, limit)
            if (found.isEmpty()) {
                return ToolResult.text(if (query.isEmpty()) "还没有记住任何事。" else "没有找到和「$query」相关的记忆。")
            }
            repo.markUsed(found.map { it.id }, clock())
            return ToolResult.text(found.joinToString("\n") { describe(it) })
        }
    }

    private class ForgetTool(private val repo: MemoryRepository) : Tool {
        override val spec = ToolSpec(
            name = FORGET,
            description = "忘掉一条记忆。用户说「别记这个了」「忘掉…」，或发现某条已经过时、记错时用。" +
                "编号来自 memory_search 的结果；不确定是哪一条时先搜一下。",
            inputSchema = buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("id") {
                        put("type", "string")
                        put("description", "要忘掉的那条记忆的编号")
                    }
                }
                putJsonArray("required") { add(JsonPrimitive("id")) }
            },
            group = ToolGroups.MEMORY,
        )

        override suspend fun execute(call: ToolCall, context: ToolContext): ToolResult {
            val id = call.input.string("id")?.trim().orEmpty()
            if (id.isEmpty()) return ToolResult.error("请给出要忘掉的记忆编号。")
            val item = repo.get(id)?.takeIf { it.botId == context.botId }
                ?: return ToolResult.error("没有编号为 $id 的记忆。可以先用 $SEARCH 查一下编号。")
            repo.delete(item.id)
            return ToolResult.text("已忘掉：${item.content}")
        }
    }
}

/** 把置顶记忆和与最近几句话相关的几条记忆，连同「什么时候该记」的说明拼进系统提示词。 */
class MemoryPromptContributor(
    private val repo: MemoryRepository,
    private val clock: () -> Long = System::currentTimeMillis,
) : PromptContributor {
    override suspend fun contribute(bot: BotConfig, session: Session, history: List<ChatMessage>): String? {
        if (ToolGroups.MEMORY !in bot.enabledToolGroups) return null

        val pinned = repo.pinned(bot.id)
        val query = recentUserText(history)
        val related = if (query.isBlank()) emptyList() else repo.search(bot.id, query, RELATED_LIMIT + pinned.size)
        val chosen = (pinned + related.filter { r -> pinned.none { it.id == r.id } })
            .let { fitBudget(it) }

        val sb = StringBuilder()
        if (chosen.isNotEmpty()) {
            sb.append("## 你记得的关于用户的事\n")
            sb.append("这些是你以前记下的，可能已经过时；和用户刚说的冲突时，以用户刚说的为准，并更新或忘掉旧的。\n")
            chosen.forEach { sb.append("- ").append(if (it.pinned) "【重要】" else "").append(it.content.take(ITEM_CAP)).append('\n') }
            sb.append('\n')
            repo.markUsed(chosen.map { it.id }, clock())
        }
        sb.append(GUIDE)
        return sb.toString().trimEnd()
    }

    /** 最近几条用户说的话拼起来当检索词，工具结果之类没有文字的消息自然被跳过。 */
    private fun recentUserText(history: List<ChatMessage>): String =
        history.asReversed()
            .filter { it.role == Role.USER }
            .map { it.text.trim() }
            .filter { it.isNotEmpty() }
            .take(RECENT_USER_MESSAGES)
            .joinToString("\n")
            .take(QUERY_CAP)

    /** 总字数封顶：置顶的先占位，放不下的丢掉。 */
    private fun fitBudget(items: List<MemoryItem>): List<MemoryItem> {
        var used = 0
        val out = ArrayList<MemoryItem>()
        for (item in items) {
            val cost = item.content.take(ITEM_CAP).length + 2
            if (used + cost > TOTAL_CAP) break
            used += cost
            out += item
        }
        return out
    }

    private companion object {
        const val RELATED_LIMIT = 6
        const val RECENT_USER_MESSAGES = 3
        const val QUERY_CAP = 400
        const val ITEM_CAP = 200
        const val TOTAL_CAP = 1_200

        const val GUIDE = "## 关于长期记忆\n" +
            "- 用户明确说出稳定的偏好、事实、身份信息或长期安排时（比如「我不吃香菜」「我在杭州上班」），用 ${MemoryTools.SAVE} 记下，一条一件事、写成完整的短句。\n" +
            "- 这些不要记：一次性的事（今天几点开会）、临时的想法、你自己的猜测；密码、验证码、银行卡号、身份证号等敏感信息一律不记。\n" +
            "- 用户让你忘掉，或发现某条记错、过时了，用 ${MemoryTools.FORGET} 删掉；想不起细节时用 ${MemoryTools.SEARCH} 查。\n" +
            "- 记完不用大张旗鼓地汇报，自然地接着聊就好。"
    }
}
