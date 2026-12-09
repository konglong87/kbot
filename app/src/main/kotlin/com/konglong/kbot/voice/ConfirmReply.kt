package com.konglong.kbot.voice

/** 用户对「要不要执行这个操作」的口头回答。 */
enum class ConfirmReply { APPROVE, DENY, UNCLEAR }

object ConfirmReplyParser {
    private val denyWords = listOf("不", "拒", "别", "取消", "算了", "否", "没有")
    /** 意思明确的词，句子里出现就算。 */
    private val strongApprove = listOf("同意", "允许", "可以", "确认", "执行", "继续")
    /** 太口语的词（「好」「行」「是」）只在整句就是它的时候才算，免得「你好」「还行吧」被当成同意。 */
    private val weakApprove = setOf("好", "好的", "好好", "行", "是", "是的", "对", "对的")
    private val fillers = "嗯啊呃哦呀吧"
    private val denyEnglish = setOf("no", "nope", "deny", "cancel", "stop")
    private val approveEnglish = setOf("yes", "yeah", "ok", "okay", "sure")
    private val ignored = Regex("[\\s，。！？,.!?、~～…]+")

    /** 涉及付款、发消息这类操作，宁可听不懂也别听错：含否定词就算拒绝，同意必须是简短明确的一句。 */
    fun parse(heard: String?): ConfirmReply {
        // 「没问题」是同意，先换掉，免得被「没」误判成否定
        val t = heard.orEmpty().replace(ignored, "").lowercase().replace("没问题", "同意")
        if (t.isEmpty()) return ConfirmReply.UNCLEAR
        if (t in denyEnglish || denyWords.any { t.contains(it) }) return ConfirmReply.DENY
        if (t in approveEnglish) return ConfirmReply.APPROVE
        if (t.length <= MAX_APPROVE_LEN && strongApprove.any { t.contains(it) }) return ConfirmReply.APPROVE
        if (t.filterNot { it in fillers } in weakApprove) return ConfirmReply.APPROVE
        return ConfirmReply.UNCLEAR
    }

    private const val MAX_APPROVE_LEN = 10
}
