package com.konglong.kbot.core.agent

import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.ContentBlock

/**
 * 发给模型之前，对历史里「又大又旧」的工具结果瘦身的规则。
 *
 * - 工具结果里的截图至少保留最近 [keepImages] 张，更早的换成一句话。
 * - 工具结果里的整屏读屏文字至少保留最近 [keepScreens] 份，更早的压成一行（保留「屏幕 宽x高，应用…，共 N 个控件」那一行）。
 * - 攒够 [imageBatch] 张、[screenBatch] 份才压一次。每一步都压的话，历史每次都在变，模型服务没法复用上一步的缓存；
 *   默认最多留 6 份整屏文字、4 张截图。填 1 就是一超过立刻压。
 * - 正文不超过 [minScreenBodyChars] 个字的读屏结果不动，压了也省不了多少。
 */
data class ContextTrimPolicy(
    val keepImages: Int = 2,
    val keepScreens: Int = 2,
    val minScreenBodyChars: Int = 200,
    val imageBatch: Int = 3,
    val screenBatch: Int = 5,
) {
    init { require(imageBatch > 0 && screenBatch > 0) }

    /** 不等攒够，超过就压：上下文放不下时用。 */
    fun tight() = copy(imageBatch = 1, screenBatch = 1)
}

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
        val inner = messages.flatMap { it.content }.filterIsInstance<ContentBlock.ToolResult>().flatMap { it.content }
        var imagesLeft = kept(inner.count { it is ContentBlock.Image }, policy.keepImages, policy.imageBatch)
        var screensLeft = kept(inner.count { it is ContentBlock.Text && screenHeader.containsMatchIn(it.text) }, policy.keepScreens, policy.screenBatch)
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

    /** 一共 [total] 份时留几份。压掉的份数总是 [batch] 的整数倍，所以两次压缩之间，前面的内容一个字都不变。 */
    private fun kept(total: Int, keep: Int, batch: Int): Int {
        val extra = (total - keep.coerceAtLeast(0)).coerceAtLeast(0)
        return total - extra / batch * batch
    }

    private fun shrinkScreen(text: ContentBlock.Text, header: MatchResult, policy: ContextTrimPolicy): ContentBlock.Text {
        val body = text.text.substring(header.range.last + 1)
        if (body.length <= policy.minScreenBodyChars) return text
        val prefix = text.text.substring(0, header.range.first)
        return ContentBlock.Text("$prefix$SCREEN_OMITTED${header.value}）")
    }
}
