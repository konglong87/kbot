package com.konglong.kbot.core.agent

import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.ContentBlock

/**
 * 发给模型之前，对历史里「又大又旧」的工具结果瘦身的规则。
 *
 * - 工具结果里的截图只保留最近 [keepImages] 张，更早的换成一句话。
 * - 工具结果里的整屏读屏文字只保留最近 [keepScreens] 份，更早的压成一行（保留「屏幕 宽x高，应用…，共 N 个控件」那一行）。
 * - 正文不超过 [minScreenBodyChars] 个字的读屏结果不动，压了也省不了多少。
 */
data class ContextTrimPolicy(
    val keepImages: Int = 2,
    val keepScreens: Int = 2,
    val minScreenBodyChars: Int = 200,
)

/**
 * 长任务里每一步都会带回一张截图或一整屏控件文字，历史越滚越大，最终撞上模型的上下文上限。
 * 这里只改「发给模型的请求」：落库的消息、界面显示的消息一个字都不动。
 *
 * 只改工具结果里面的内容块，不增删消息、不增删块，所以每个工具调用后面仍然跟着它的结果，
 * 两家接口要求的「调用和结果成对」不会被破坏。结果是纯函数：同样的历史得到同样的输出，
 * 对输出再裁一次不会再变。
 */
object ContextTrimmer {
    /** 读屏结果里「屏幕 1080x2400，应用 …」这一行，是整屏文字的开头。和读屏压缩器的表头格式对应。 */
    private val screenHeader = Regex("(?m)^屏幕 \\d+x\\d+[^\\n]*")

    const val IMAGE_OMITTED = "（较早的截图已省略）"
    private const val SCREEN_OMITTED = "（较早的屏幕内容已省略。当时的屏幕："

    fun trim(messages: List<ChatMessage>, policy: ContextTrimPolicy = ContextTrimPolicy()): List<ChatMessage> {
        if (messages.isEmpty()) return messages
        var imagesLeft = policy.keepImages.coerceAtLeast(0)
        var screensLeft = policy.keepScreens.coerceAtLeast(0)
        var changed = false
        val out = arrayOfNulls<ChatMessage>(messages.size)

        // 从最新往旧走：先遇到的算「最近」，名额用完之后遇到的都压缩。
        for (mi in messages.indices.reversed()) {
            val message = messages[mi]
            val blocks = message.content
            val newBlocks = arrayOfNulls<ContentBlock>(blocks.size)
            var messageChanged = false
            for (bi in blocks.indices.reversed()) {
                val block = blocks[bi]
                if (block !is ContentBlock.ToolResult) {
                    newBlocks[bi] = block
                    continue
                }
                val inner = block.content
                val newInner = arrayOfNulls<ContentBlock>(inner.size)
                var innerChanged = false
                for (ii in inner.indices.reversed()) {
                    val item = inner[ii]
                    val replaced: ContentBlock = when (item) {
                        is ContentBlock.Image ->
                            if (imagesLeft > 0) { imagesLeft--; item } else ContentBlock.Text(IMAGE_OMITTED)
                        is ContentBlock.Text -> {
                            val header = screenHeader.find(item.text)
                            when {
                                header == null -> item
                                screensLeft > 0 -> { screensLeft--; item }
                                else -> shrinkScreen(item, header, policy)
                            }
                        }
                        else -> item
                    }
                    if (replaced !== item) innerChanged = true
                    newInner[ii] = replaced
                }
                if (innerChanged) {
                    messageChanged = true
                    newBlocks[bi] = block.copy(content = newInner.map { it!! })
                } else {
                    newBlocks[bi] = block
                }
            }
            if (messageChanged) {
                changed = true
                out[mi] = message.copy(content = newBlocks.map { it!! })
            } else {
                out[mi] = message
            }
        }
        return if (changed) out.map { it!! } else messages
    }

    private fun shrinkScreen(text: ContentBlock.Text, header: MatchResult, policy: ContextTrimPolicy): ContentBlock.Text {
        val body = text.text.substring(header.range.last + 1)
        if (body.length <= policy.minScreenBodyChars) return text
        val prefix = text.text.substring(0, header.range.first)
        return ContentBlock.Text("$prefix$SCREEN_OMITTED${header.value}）")
    }
}
