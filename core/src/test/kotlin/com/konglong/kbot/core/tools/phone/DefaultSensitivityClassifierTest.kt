package com.konglong.kbot.core.tools.phone

import com.konglong.kbot.core.confirm.SensitiveKind
import com.konglong.kbot.core.screen.Bounds
import com.konglong.kbot.core.screen.ScrollDirection
import com.konglong.kbot.core.screen.ScreenAction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DefaultSensitivityClassifierTest {
    private val c = DefaultSensitivityClassifier()

    private fun tapKind(label: String): SensitiveKind? =
        c.classify(ScreenAction.TapNode(1), snapshotOf(button(1, label)))?.kind

    @Test
    fun `付款转账`() {
        for (l in listOf("立即支付", "确认付款", "转账", "提交订单", "Pay now", "Checkout", "充值")) {
            assertEquals(SensitiveKind.PAYMENT, tapKind(l), l)
        }
    }

    @Test
    fun `发送消息`() {
        for (l in listOf("发送", "Send", "发布", "回复")) assertEquals(SensitiveKind.SEND_MESSAGE, tapKind(l), l)
    }

    @Test
    fun `删除`() {
        for (l in listOf("删除", "清空聊天记录", "卸载", "Delete", "恢复出厂设置")) assertEquals(SensitiveKind.DELETE, tapKind(l), l)
    }

    @Test
    fun `授权`() {
        for (l in listOf("允许", "始终允许", "授权", "Allow")) assertEquals(SensitiveKind.PERMISSION, tapKind(l), l)
    }

    @Test
    fun `账号`() {
        for (l in listOf("退出登录", "注销账号", "修改密码", "Log out")) assertEquals(SensitiveKind.ACCOUNT, tapKind(l), l)
    }

    @Test
    fun `普通按钮不拦`() {
        for (l in listOf("返回", "下一步", "搜索", "无线网络", "设置", "Wi-Fi", "Display", "取消")) assertNull(tapKind(l), l)
    }

    @Test
    fun `拒绝类按钮不当成授权`() {
        for (l in listOf("不允许", "禁止", "拒绝", "Don't allow")) assertNull(tapKind(l), l)
    }

    @Test
    fun `支付设置之类不当成付款`() {
        for (l in listOf("支付方式", "支付设置", "Payment methods")) assertNull(tapKind(l), l)
    }

    @Test
    fun `发送验证码不算发消息`() {
        assertNull(tapKind("发送验证码"))
    }

    @Test
    fun `过长的文字只认付款、删除、账号这类高风险词`() {
        // 发送、授权这类词在正文里太常见，长文字不按它们判断
        assertNull(tapKind("这是一段很长很长很长很长的说明文字，里面碰巧提到了发送这个词但它不是按钮"))
        // 高风险词不能靠把文字写长来躲过检查
        assertEquals(SensitiveKind.DELETE, tapKind("这是一段很长很长很长很长的说明文字，里面碰巧提到了删除这个词但它不是按钮"))
    }

    @Test
    fun `付款优先于发送`() {
        assertEquals(SensitiveKind.PAYMENT, tapKind("发送红包支付"))
    }

    @Test
    fun `按坐标点击也识别并找到可点击祖先`() {
        val row = uiNode(1, null, cls = "android.widget.LinearLayout", b = Bounds(0, 100, 1080, 300)) { it.copy(clickable = true) }
        val label = uiNode(2, "确认支付", parent = 1, b = Bounds(300, 150, 700, 250))
        val s = c.classify(ScreenAction.Tap(500, 200), snapshotOf(row, label))
        assertEquals(SensitiveKind.PAYMENT, s?.kind)
    }

    @Test
    fun `付款说明里带上屏幕上的金额`() {
        val s = c.classify(
            ScreenAction.TapNode(1),
            snapshotOf(button(1, "立即支付"), uiNode(2, "合计 ¥128.50")),
        )
        assertNotNull(s)
        assertTrue(s.summary.contains("¥128.50"), s.summary)
        assertTrue(s.summary.contains("立即支付"))
    }

    @Test
    fun `发送说明里带上输入框内容`() {
        val edit = uiNode(2, "明天见", cls = "android.widget.EditText") { it.copy(editable = true) }
        val s = c.classify(ScreenAction.TapNode(1), snapshotOf(button(1, "发送"), edit))
        assertTrue(s!!.summary.contains("明天见"), s.summary)
    }

    @Test
    fun `按钮文字在子控件里也能识别`() {
        val btn = uiNode(1, null, cls = "android.widget.FrameLayout") { it.copy(clickable = true) }
        val t = uiNode(2, "删除", parent = 1)
        assertEquals(SensitiveKind.DELETE, c.classify(ScreenAction.TapNode(1), snapshotOf(btn, t))?.kind)
    }

    @Test
    fun `没有快照或找不到控件时不拦`() {
        assertNull(c.classify(ScreenAction.TapNode(1), null))
        assertNull(c.classify(ScreenAction.TapNode(9), snapshotOf(button(1, "删除"))))
        assertNull(c.classify(ScreenAction.Tap(5000, 5000), snapshotOf(button(1, "删除"))))
    }

    @Test
    fun `输入银行卡号样的数字`() {
        val s = c.classify(ScreenAction.InputText("6222 0212 3456 7890 123"), snapshotOf())
        assertEquals(SensitiveKind.PAYMENT, s?.kind)
    }

    @Test
    fun `往密码框输入`() {
        val pwd = uiNode(1, null, cls = "android.widget.EditText\$Password") { it.copy(editable = true) }
        assertEquals(SensitiveKind.ACCOUNT, c.classify(ScreenAction.InputText("abc", nodeId = 1), snapshotOf(pwd))?.kind)
        val code = uiNode(1, null, cls = "android.widget.EditText") { it.copy(editable = true, hint = "请输入验证码") }
        assertEquals(SensitiveKind.ACCOUNT, c.classify(ScreenAction.InputText("123456", nodeId = 1), snapshotOf(code))?.kind)
    }

    @Test
    fun `普通输入不拦`() {
        val edit = uiNode(1, null, cls = "android.widget.EditText") { it.copy(editable = true, hint = "搜索") }
        assertNull(c.classify(ScreenAction.InputText("天气", nodeId = 1), snapshotOf(edit)))
        assertNull(c.classify(ScreenAction.InputText("13800138000"), snapshotOf()))
    }

    @Test
    fun `其他动作不拦`() {
        val s = snapshotOf(button(1, "删除"))
        for (a in listOf(ScreenAction.Back, ScreenAction.Home, ScreenAction.Scroll(ScrollDirection.DOWN), ScreenAction.LaunchApp("x"),
            ScreenAction.Swipe(0, 0, 1, 1))) {
            assertNull(c.classify(a, s), a.toString())
        }
    }
}
