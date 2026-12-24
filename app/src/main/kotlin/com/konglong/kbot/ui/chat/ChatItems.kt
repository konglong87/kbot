package com.konglong.kbot.ui.chat

import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.model.Role
import com.konglong.kbot.core.repo.StoredMessage
import com.konglong.kbot.core.tool.ToolLabels
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 聊天列表里的一项。[key] 在列表里唯一且稳定，给 LazyColumn 用。 */
sealed interface ChatItem {
    val key: String

    data class User(override val key: String, val text: String, val images: List<ContentBlock.Image>) : ChatItem
    data class Assistant(override val key: String, val text: String) : ChatItem

    /** 连续的工具调用收成一组。 */
    data class ToolGroup(override val key: String, val steps: List<ToolStep>) : ChatItem
}

data class ToolStep(
    val toolUseId: String,
    val name: String,
    /** 一句话摘要：优先用运行时事件里给的，没有就从参数里拼。 */
    val summary: String,
    val input: JsonObject,
    /** null 表示还没有结果（正在执行，或者这一轮被中断了）。 */
    val result: ToolOutcome?,
)

data class ToolOutcome(val isError: Boolean, val text: String, val images: List<ContentBlock.Image>) {
    /** 结果的一句话预览。 */
    val preview: String
        get() = ToolLabels.briefResult(text, PREVIEW_MAX).ifEmpty { if (images.isNotEmpty()) "［图片］" else "" }

    private companion object { const val PREVIEW_MAX = 80 }
}

/**
 * 把仓库里的消息整理成列表项：
 * - 用户消息里的文字和图片 → [ChatItem.User]；
 * - 助手消息里的文字 → [ChatItem.Assistant]；
 * - 助手的工具调用和随后 USER 消息里的工具结果按 id 配对，相邻的步骤并进同一个 [ChatItem.ToolGroup]。
 *
 * [liveSummaries] 是运行时事件里带来的摘要（toolUseId → 一句话），没有就退回到从参数拼。
 */
fun buildChatItems(messages: List<StoredMessage>, liveSummaries: Map<String, String> = emptyMap()): List<ChatItem> {
    val items = mutableListOf<ChatItem>()

    fun addStep(groupKey: String, step: ToolStep) {
        val last = items.lastOrNull()
        if (last is ChatItem.ToolGroup) items[items.lastIndex] = last.copy(steps = last.steps + step)
        else items += ChatItem.ToolGroup(groupKey, listOf(step))
    }

    fun attachResult(block: ContentBlock.ToolResult, fallbackKey: String) {
        val outcome = ToolOutcome(
            isError = block.isError,
            text = block.content.filterIsInstance<ContentBlock.Text>().joinToString("\n") { it.text },
            images = block.content.filterIsInstance<ContentBlock.Image>(),
        )
        for (idx in items.indices.reversed()) {
            val item = items[idx] as? ChatItem.ToolGroup ?: continue
            val pos = item.steps.indexOfFirst { it.toolUseId == block.toolUseId }
            if (pos >= 0) {
                items[idx] = item.copy(steps = item.steps.toMutableList().also { it[pos] = it[pos].copy(result = outcome) })
                return
            }
        }
        // 找不到对应的调用（历史被截断之类）：单独显示一步，别丢信息
        addStep(fallbackKey, ToolStep(block.toolUseId, "工具", outcome.preview, JsonObject(emptyMap()), outcome))
    }

    for (stored in messages) {
        val base = "m${stored.id}"
        stored.message.content.forEachIndexed { idx, block ->
            val key = "$base-$idx"
            when (block) {
                is ContentBlock.Text -> if (block.text.isNotBlank()) {
                    val last = items.lastOrNull()
                    when {
                        stored.message.role != Role.USER -> items += ChatItem.Assistant(key, block.text)
                        // 图片排在文字前面时，文字并进同一项
                        last is ChatItem.User && last.key.startsWith("$base-") && last.text.isEmpty() ->
                            items[items.lastIndex] = last.copy(text = block.text)
                        else -> items += ChatItem.User(key, block.text, emptyList())
                    }
                }
                is ContentBlock.Image -> {
                    val last = items.lastOrNull()
                    // 紧跟在同一条用户消息里的图片归到那一项
                    if (last is ChatItem.User && last.key.startsWith("$base-")) items[items.lastIndex] = last.copy(images = last.images + block)
                    else items += ChatItem.User(key, "", listOf(block))
                }
                is ContentBlock.ToolUse -> addStep(
                    key,
                    ToolStep(block.id, block.name, liveSummaries[block.id] ?: ToolLabels.describeCall(block.name, block.input), block.input, null),
                )
                is ContentBlock.ToolResult -> attachResult(block, key)
                is ContentBlock.Reasoning -> Unit // 加密的，看不了
            }
        }
    }
    return items
}

/** 从参数里拼一句话：「key=值, key=值」，过长截断。 */
fun summarizeToolInput(input: JsonObject, maxLength: Int = 60): String {
    if (input.isEmpty()) return ""
    val text = input.entries.joinToString("，") { (k, v) -> "$k=${briefValue(v)}" }
    return if (text.length <= maxLength) text else text.take(maxLength - 1) + "…"
}

private fun briefValue(v: JsonElement): String = when (v) {
    is JsonNull -> "null"
    is JsonPrimitive -> v.content
    is JsonArray -> "[${v.size}项]"
    is JsonObject -> "{…}"
}.replace('\n', ' ')
