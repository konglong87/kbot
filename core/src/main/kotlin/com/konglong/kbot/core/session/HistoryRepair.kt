package com.konglong.kbot.core.session

import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.model.Role
import com.konglong.kbot.core.tool.ToolResult

/**
 * 两家接口都要求每个工具调用紧跟着对应的结果。进程被杀、中途出错都可能留下没有结果的调用，
 * 带着这样的历史去请求会被服务端直接拒绝。这里在内存里给缺结果的调用补一条「中断」结果（不改库）。
 */
internal fun repairDanglingToolUses(history: List<ChatMessage>): List<ChatMessage> {
    val out = ArrayList<ChatMessage>(history.size + 1)
    var i = 0
    while (i < history.size) {
        val message = history[i]
        out += message
        i++
        if (message.role != Role.ASSISTANT) continue
        val calls = message.toolUses
        if (calls.isEmpty()) continue
        val next = history.getOrNull(i)?.takeIf { it.role == Role.USER }
        val answered = next?.content?.filterIsInstance<ContentBlock.ToolResult>()?.map { it.toolUseId }?.toSet().orEmpty()
        val missing = calls.filter { it.id !in answered }
        if (missing.isEmpty()) continue
        val filler = missing.map { ToolResult.error("这一步被中断了，没有执行。").toBlock(it.id) }
        if (next != null) {
            // 工具结果必须排在用户消息的最前面。
            out += next.copy(content = filler + next.content)
            i++
        } else {
            out += ChatMessage(Role.USER, filler)
        }
    }
    return out
}
