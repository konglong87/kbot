package com.konglong.kbot.core.automation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NotificationRuleTest {
    private val own = "com.konglong.kbot"

    @Test
    fun `包名为空匹配任意应用，但永远不匹配自己`() {
        val any = Trigger.OnNotification()
        assertTrue(NotificationRule.matchesPackage(any, "com.tencent.mm", own))
        assertFalse(NotificationRule.matchesPackage(any, own, own))
    }

    @Test
    fun `指定包名只匹配它`() {
        val rule = Trigger.OnNotification(packageName = "com.tencent.mm")
        assertTrue(NotificationRule.matchesPackage(rule, "com.tencent.mm", own))
        assertFalse(NotificationRule.matchesPackage(rule, "com.other", own))
    }

    @Test
    fun `没有关键词就不需要读内容`() {
        assertFalse(NotificationRule.needsText(Trigger.OnNotification()))
        assertFalse(NotificationRule.needsText(Trigger.OnNotification(keyword = "  ")))
        assertTrue(NotificationRule.needsText(Trigger.OnNotification(keyword = "快递")))
    }

    @Test
    fun `关键词不分大小写，多个词命中任意一个`() {
        val rule = Trigger.OnNotification(keyword = "快递, OTP")
        assertTrue(NotificationRule.matchesKeyword(rule, "您的快递已到"))
        assertTrue(NotificationRule.matchesKeyword(rule, "your otp is 1234"))
        assertFalse(NotificationRule.matchesKeyword(rule, "今晚吃什么"))
    }

    @Test
    fun `片段去掉多余空白并限长`() {
        assertEquals("张三：你好 吗", NotificationRule.snippet("张三", " 你好\n  吗 "))
        val long = NotificationRule.snippet(null, "a".repeat(500), maxChars = 10)
        assertEquals("a".repeat(10) + "…", long)
    }
}
