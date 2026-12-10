package com.konglong.kbot.core.automation

/**
 * 通知触发的匹配规则。分两步，是为了「只读与规则有关的内容」：
 * 先只看包名（[matchesPackage]），包名对得上、而且规则里有关键词，才去读通知的文字再 [matchesKeyword]。
 */
object NotificationRule {
    /** kbot 自己发的通知永远不触发，免得自己的提醒又拉起自己。 */
    fun matchesPackage(rule: Trigger.OnNotification, packageName: String, ownPackage: String): Boolean {
        if (packageName == ownPackage) return false
        val wanted = rule.packageName?.trim().orEmpty()
        return wanted.isEmpty() || wanted == packageName
    }

    fun needsText(rule: Trigger.OnNotification): Boolean = !rule.keyword.isNullOrBlank()

    /** 关键词不分大小写；多个词用空格或逗号隔开，命中任意一个即可。没写关键词视为不看内容。 */
    fun matchesKeyword(rule: Trigger.OnNotification, text: String): Boolean {
        val words = keywords(rule)
        if (words.isEmpty()) return true
        return words.any { text.contains(it, ignoreCase = true) }
    }

    private fun keywords(rule: Trigger.OnNotification): List<String> =
        rule.keyword.orEmpty().split(' ', ',', '，', '、', '\n').map { it.trim() }.filter { it.isNotEmpty() }

    /** 给 bot 看的通知片段：只取标题和正文，限长，去掉多余空白。 */
    fun snippet(title: String?, body: String?, maxChars: Int = 160): String {
        val joined = listOfNotNull(title, body).map { it.trim() }.filter { it.isNotEmpty() }.joinToString("：")
        val flat = joined.replace(Regex("\\s+"), " ")
        return if (flat.length <= maxChars) flat else flat.take(maxChars) + "…"
    }
}
