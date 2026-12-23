package com.konglong.kbot.core.tools.phone

import com.konglong.kbot.core.confirm.ConfirmationDecision
import com.konglong.kbot.core.confirm.ConfirmationGate
import com.konglong.kbot.core.confirm.ConfirmationRequest
import com.konglong.kbot.core.confirm.SensitiveKind
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.screen.ActionOutcome
import com.konglong.kbot.core.screen.Bounds
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.ScreenAction
import com.konglong.kbot.core.screen.ScreenController
import com.konglong.kbot.core.screen.ScreenSnapshot
import com.konglong.kbot.core.screen.Screenshot
import com.konglong.kbot.core.tool.ToolCall
import com.konglong.kbot.core.tool.ToolContext
import com.konglong.kbot.core.tool.ToolResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 开源前安全审查的 H1（bot 操作 kbot 自己）和 M1（敏感操作识别被绕过）的复现测试。 */
class SecurityHardeningTest {
    private val own = "com.konglong.kbot"
    private val c = DefaultSensitivityClassifier()

    private class Screen(private val reads: MutableList<ScreenSnapshot>) : ScreenController {
        override val target: DisplayTarget = DisplayTarget.Main
        val actions = mutableListOf<ScreenAction>()
        override suspend fun read(): ScreenSnapshot = if (reads.size > 1) reads.removeAt(0) else reads[0]
        override suspend fun perform(action: ScreenAction): ActionOutcome { actions += action; return ActionOutcome(true) }
        override suspend fun screenshot(): Screenshot? = null
    }

    private class Ctx(val screen: Screen) : ToolContext {
        val asked = mutableListOf<ConfirmationRequest>()
        override val sessionId = "s1"
        override val botId = "b1"
        override val confirmations = ConfirmationGate { asked += it; ConfirmationDecision.DENIED }
        override suspend fun screen(): ScreenController = screen
    }

    // 同一个用例里共用一套工具，读屏缓存才会在调用之间保留
    private val tools = PhoneTools.create(c, PhoneToolConfig(ownPackage = own)).associateBy { it.spec.name }

    private suspend fun run(tool: String, ctx: Ctx, input: JsonObject = JsonObject(emptyMap())): ToolResult =
        tools.getValue(tool).execute(ToolCall("t", tool, input), ctx)

    private fun text(r: ToolResult) = (r.content.first() as ContentBlock.Text).text

    // ---- H1 ----

    @Test
    fun `不能打开 kbot 自己，按包名或应用名都不行`() = runTest {
        for (name in listOf(own, "kbot", "KBot")) {
            val ctx = Ctx(Screen(mutableListOf(snapshotOf(button(1, "设置")))))
            val r = run("open_app", ctx, buildJsonObject { put("package_name", name) })
            assertTrue(r.isError, name)
            assertTrue(ctx.screen.actions.isEmpty(), name)
        }
    }

    @Test
    fun `屏幕是 kbot 自己的界面时，点击、输入、滑动都被拒`() = runTest {
        val kbotScreen = snapshotOf(button(1, "保存"), pkg = own)
        for ((tool, input) in listOf(
            "tap" to buildJsonObject { put("node_id", 1) },
            "tap" to buildJsonObject { put("x", 500); put("y", 150) },
            "input_text" to buildJsonObject { put("text", "http://example.invalid") },
            "swipe" to buildJsonObject { put("from_x", 100); put("from_y", 100); put("to_x", 900); put("to_y", 100) },
        )) {
            val ctx = Ctx(Screen(mutableListOf(kbotScreen)))
            val r = run(tool, ctx, input)
            assertTrue(r.isError, "$tool $input")
            assertTrue(text(r).contains("kbot 自己的界面"), text(r))
            assertTrue(ctx.screen.actions.isEmpty(), "$tool 不该执行")
        }
    }

    @Test
    fun `在 kbot 界面上仍可以返回和回桌面，用来离开`() = runTest {
        val ctx = Ctx(Screen(mutableListOf(snapshotOf(button(1, "保存"), pkg = own))))
        assertFalse(run("go_home", ctx).isError)
        assertEquals(listOf<ScreenAction>(ScreenAction.Home), ctx.screen.actions)
    }

    // ---- M1：分类器 ----

    private val paySheet = arrayOf(
        uiNode(1, "订单金额 ¥128.00"),
        button(2, "确定", b = Bounds(0, 2000, 1080, 2100)),
    )

    @Test
    fun `长按和滑动也会被识别`() {
        val slider = button(1, "滑动完成支付", b = Bounds(0, 2000, 1080, 2100))
        assertEquals(SensitiveKind.PAYMENT, c.classify(ScreenAction.Swipe(100, 2050, 1000, 2050), snapshotOf(slider))?.kind)
        val del = button(1, "删除", b = Bounds(0, 500, 1080, 600))
        assertEquals(SensitiveKind.DELETE, c.classify(ScreenAction.LongPress(500, 550), snapshotOf(del))?.kind)
    }

    @Test
    fun `故意写得很长的按钮文字躲不过付款和删除`() {
        val long = "为了更好地为您服务请仔细阅读以下内容后点击此处立即确认支付"
        assertTrue(long.length > 24)
        assertEquals(SensitiveKind.PAYMENT, c.classify(ScreenAction.TapNode(1), snapshotOf(button(1, long)))?.kind)
    }

    @Test
    fun `付款页上的「确定」会被识别`() {
        assertEquals(SensitiveKind.PAYMENT, c.classify(ScreenAction.TapNode(2), snapshotOf(*paySheet))?.kind)
        assertEquals(SensitiveKind.PAYMENT, c.classify(ScreenAction.Tap(500, 2050), snapshotOf(*paySheet))?.kind)
        val en = arrayOf(uiNode(1, "Delete this album?"), button(2, "OK"))
        assertEquals(SensitiveKind.DELETE, c.classify(ScreenAction.TapNode(2), snapshotOf(*en))?.kind)
    }

    @Test
    fun `点在没有文字的位置时，同屏有付款线索也要问`() {
        val web = arrayOf(uiNode(1, "支付金额 ¥99"), uiNode(2, null, cls = "android.webkit.WebView", b = Bounds(0, 1000, 1080, 2300)))
        assertEquals(SensitiveKind.PAYMENT, c.classify(ScreenAction.Tap(500, 1500), snapshotOf(*web))?.kind)
    }

    @Test
    fun `普通界面上的「确定」、无字位置和滑动不打扰`() {
        val plain = arrayOf(uiNode(1, "显示"), uiNode(2, "深色主题"), button(3, "确定"))
        assertNull(c.classify(ScreenAction.TapNode(3), snapshotOf(*plain)))
        assertNull(c.classify(ScreenAction.Tap(500, 2200), snapshotOf(*plain)))
        assertNull(c.classify(ScreenAction.Swipe(500, 2000, 500, 500), snapshotOf(*plain)))
        assertNull(c.classify(ScreenAction.TapNode(1), snapshotOf(button(1, "这是一段很长的普通说明文字，介绍了显示设置里各个选项的含义"))))
    }

    // ---- M1：执行前用最新读屏 ----

    @Test
    fun `执行前重新读屏，用最新界面判断而不是旧缓存`() = runTest {
        val old = snapshotOf(uiNode(1, "显示"), button(2, "确定", b = Bounds(0, 2000, 1080, 2100)))
        val now = snapshotOf(*paySheet)
        val ctx = Ctx(Screen(mutableListOf(old, now)))
        run("read_screen", ctx)
        val r = run("tap", ctx, buildJsonObject { put("x", 500); put("y", 2050) })
        assertTrue(r.isError, text(r))
        assertEquals(SensitiveKind.PAYMENT, ctx.asked.single().kind)
        assertTrue(ctx.screen.actions.isEmpty())
    }

    @Test
    fun `编号指向的控件在读屏之后变了就拒绝，让模型重新看`() = runTest {
        val old = snapshotOf(button(1, "下一页"))
        val now = snapshotOf(button(1, "立即领取", b = Bounds(0, 900, 1080, 1000)))
        val ctx = Ctx(Screen(mutableListOf(old, now)))
        run("read_screen", ctx)
        val r = run("tap", ctx, buildJsonObject { put("node_id", 1) })
        assertTrue(r.isError, text(r))
        assertTrue(text(r).contains("变了"), text(r))
        assertTrue(ctx.screen.actions.isEmpty())
    }

    @Test
    fun `长按的控件在读屏之后变了也拒绝`() = runTest {
        val old = snapshotOf(button(1, "照片"))
        val now = snapshotOf(button(1, "聊天记录"))
        val ctx = Ctx(Screen(mutableListOf(old, now)))
        run("read_screen", ctx)
        val r = run("long_press", ctx, buildJsonObject { put("node_id", 1) })
        assertTrue(r.isError, text(r))
        assertTrue(text(r).contains("变了"), text(r))
        assertTrue(ctx.screen.actions.isEmpty())
    }

    @Test
    fun `目标以外的变化不影响操作，目标本身、应用变了才算`() {
        val was = snapshotOf(button(1, "播放", b = Bounds(0, 100, 1080, 200)), uiNode(2, "00:01", b = Bounds(0, 900, 1080, 1000)))
        val ticking = snapshotOf(button(1, "播放", b = Bounds(0, 100, 1080, 200)), uiNode(2, "00:02", b = Bounds(0, 900, 1080, 1000)))
        assertFalse(TargetCheck.changed(ScreenAction.TapNode(1), was, ticking))
        assertFalse(TargetCheck.changed(ScreenAction.Tap(500, 150), was, ticking))
        assertTrue(TargetCheck.changed(ScreenAction.Tap(500, 950), was, ticking))
        assertTrue(TargetCheck.changed(ScreenAction.TapNode(1), was, ticking.copy(packageName = "com.other")))
        assertTrue(TargetCheck.changed(ScreenAction.Back, was, ticking.copy(packageName = "com.other")))
    }
}
