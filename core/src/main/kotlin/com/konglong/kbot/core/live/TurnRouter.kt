package com.konglong.kbot.core.live

/** Live 练习和真屏共享同一份窄词表。只接收整句最终转写，未知指令绝不转交可写工具。 */
sealed interface LiveIntent {
    data object Stop : LiveIntent
    data object Guide : LiveIntent
    data object Status : LiveIntent
    data object Unknown : LiveIntent
    data class Set(val enabled: Boolean, val needsAnchor: Boolean) : LiveIntent
}

object TurnRouter {
    private val punctuation = Regex("[\\s，。！？、,.!?「」]+")
    private val stop = Regex("(等等|等一下|停|暂停|停下|停止|算了|取消|我自己来|不用了|先别动|别动|住手|stop)(一下|吧|了)?")
    private val subject = "(?:深色主题|深色模式|暗色模式|夜间模式)"
    private val pronoun = "(?:它|这个|那个|刚才那个|刚才那个开关|这个开关|那个开关)"
    private val verb = "(打开|开启|开|关闭|关掉|关)"
    private const val PREFIX = "(?:小满)?(?:那)?(?:请)?(?:帮我|给我|替我)?(?:把)?"
    private val named = Regex("$PREFIX(?:$subject$verb|$verb(?:一下)?$subject)(?:一下|吧|好)?")
    private val follow = Regex("$PREFIX(?:$pronoun$verb|$verb(?:一下)?$pronoun?)(?:一下|吧)?")
    private val topic = Regex(subject)
    private val guide = Regex("(在哪|哪里|怎么开|怎么关|怎么打开|怎么关闭|指给我|圈出来|找一下|标出来|只告诉我|只教我|怎么弄)")
    private val negative = Regex("(别|不要|不用|不准|取消|先停|等等|算了)")
    private val status = Regex("(进度|好了吗|现在什么状态|怎么样了|做到哪了|开了吗|关了吗)")

    fun route(final: String): LiveIntent {
        val text = final.lowercase().replace(punctuation, "")
        if (stop.matches(text.removePrefix("小满"))) return LiveIntent.Stop
        if (guide.containsMatchIn(text) && (topic.containsMatchIn(text) || guide.matches(text))) return LiveIntent.Guide
        if (negative.containsMatchIn(text)) return LiveIntent.Stop
        if (status.matches(text)) return LiveIntent.Status
        val explicit = named.matchEntire(text)
        val match = explicit ?: follow.matchEntire(text) ?: return LiveIntent.Unknown
        val action = match.groupValues.drop(1).first { it.isNotEmpty() }
        return LiveIntent.Set(action.startsWith("开") || action == "打开", needsAnchor = explicit == null)
    }
}
