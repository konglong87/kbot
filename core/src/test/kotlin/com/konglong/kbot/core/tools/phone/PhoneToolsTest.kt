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
import com.konglong.kbot.core.screen.Sensitivity
import com.konglong.kbot.core.screen.SensitivityClassifier
import com.konglong.kbot.core.tool.Tool
import com.konglong.kbot.core.tool.ToolCall
import com.konglong.kbot.core.tool.ToolContext
import com.konglong.kbot.core.tool.ToolGroups
import com.konglong.kbot.core.tool.ToolResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

private class FakeScreen(
    override val target: DisplayTarget = DisplayTarget.Main,
    private val reads: MutableList<ScreenSnapshot>,
) : ScreenController {
    val actions = mutableListOf<ScreenAction>()
    var readCount = 0
    var outcome = ActionOutcome(true)
    var shot: Screenshot? = Screenshot("image/jpeg", byteArrayOf(1, 2, 3), 100, 200)
    var readError: Exception? = null

    override suspend fun read(): ScreenSnapshot {
        readError?.let { throw it }
        readCount++
        // 读到队列最后一份后一直重复它
        return if (reads.size > 1) reads.removeAt(0) else reads[0]
    }

    override suspend fun perform(action: ScreenAction): ActionOutcome {
        actions += action
        return outcome
    }

    override suspend fun screenshot() = shot
}

private class FakeContext(
    val screen: FakeScreen,
    val decision: ConfirmationDecision = ConfirmationDecision.APPROVED,
) : ToolContext {
    val asked = mutableListOf<ConfirmationRequest>()
    override val sessionId = "s1"
    override val botId = "b1"
    override val confirmations = ConfirmationGate { r -> asked += r; decision }
    override suspend fun screen(): ScreenController = screen
}

class PhoneToolsTest {
    private val never = SensitivityClassifier { _, _ -> null }

    private fun tools(c: SensitivityClassifier = never) =
        PhoneTools.create(c, PhoneToolConfig()).associateBy { it.spec.name }

    private fun json(block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject(block)

    private suspend fun Tool.run(ctx: ToolContext, input: JsonObject = JsonObject(emptyMap())) =
        execute(ToolCall("t", spec.name, input), ctx)

    private fun text(r: ToolResult) = (r.content.first() as ContentBlock.Text).text

    private val row = uiNode(1, "无线网络", cls = "android.widget.Switch", b = Bounds(0, 200, 1080, 400)) { it.copy(clickable = true) }
    private fun snap(text: String, vararg nodes: com.konglong.kbot.core.screen.UiNode, target: DisplayTarget = DisplayTarget.Main) =
        snapshotOf(*nodes, target = target, text = text)

    @Test
    fun `工具齐全且都在手机组`() {
        val t = tools()
        assertEquals(
            setOf("read_screen", "tap", "long_press", "input_text", "swipe", "scroll", "press_back", "go_home", "open_app", "take_screenshot"),
            t.keys,
        )
        for (tool in t.values) {
            assertEquals(ToolGroups.PHONE, tool.spec.group)
            assertEquals(JsonPrimitive("object"), tool.spec.inputSchema["type"])
            assertTrue(tool.spec.description.isNotBlank())
        }
    }

    @Test
    fun `读屏返回压缩文字`() = runTest {
        val screen = FakeScreen(reads = mutableListOf(snap("屏幕 A", row)))
        val r = tools().getValue("read_screen").run(FakeContext(screen))
        assertEquals("屏幕 A", text(r))
        assertFalse(r.isError)
    }

    @Test
    fun `主屏点击节点直接交给执行器并附上新屏幕`() = runTest {
        val screen = FakeScreen(reads = mutableListOf(snap("旧", row), snap("新1", row), snap("新2", row), snap("新2", row)))
        val ctx = FakeContext(screen)
        val tools = tools()
        tools.getValue("read_screen").run(ctx)
        val r = tools.getValue("tap").run(ctx, json { put("node_id", 1) })
        assertEquals(listOf<ScreenAction>(ScreenAction.TapNode(1)), screen.actions)
        assertFalse(r.isError)
        assertTrue(text(r).contains("当前屏幕：\n新2"), text(r))
        assertFalse(text(r).contains("没有明显变化"))
    }

    @Test
    fun `界面没变化时提示`() = runTest {
        val screen = FakeScreen(reads = mutableListOf(snap("同一屏", row)))
        val ctx = FakeContext(screen)
        val tools = tools()
        tools.getValue("read_screen").run(ctx)
        val r = tools.getValue("tap").run(ctx, json { put("node_id", 1) })
        assertTrue(text(r).contains("没有明显变化"))
    }

    @Test
    fun `界面稳定后不再多读`() = runTest {
        val screen = FakeScreen(reads = mutableListOf(snap("同一屏", row)))
        val ctx = FakeContext(screen)
        val tools = tools()
        tools.getValue("read_screen").run(ctx)
        val before = screen.readCount
        tools.getValue("go_home").run(ctx)
        assertEquals(2, screen.readCount - before) // 连着两次一样就停
    }

    @Test
    fun `没读过屏就点击会先自动读一次`() = runTest {
        val screen = FakeScreen(reads = mutableListOf(snap("屏", row)))
        val r = tools().getValue("tap").run(FakeContext(screen), json { put("node_id", 1) })
        assertFalse(r.isError, text(r))
        assertEquals(listOf<ScreenAction>(ScreenAction.TapNode(1)), screen.actions)
    }

    @Test
    fun `用坐标点击`() = runTest {
        val screen = FakeScreen(reads = mutableListOf(snap("屏", row)))
        tools().getValue("tap").run(FakeContext(screen), json { put("x", 300); put("y", 500) })
        assertEquals(listOf<ScreenAction>(ScreenAction.Tap(300, 500)), screen.actions)
    }

    @Test
    fun `虚拟屏点击节点换成中心坐标`() = runTest {
        val v = DisplayTarget.Virtual(7)
        val screen = FakeScreen(v, mutableListOf(snap("屏", row, target = v)))
        val ctx = FakeContext(screen)
        tools().getValue("tap").run(ctx, json { put("node_id", 1) })
        assertEquals(listOf<ScreenAction>(ScreenAction.Tap(540, 300)), screen.actions)
    }

    @Test
    fun `虚拟屏输入文字先点输入框再输入不带节点`() = runTest {
        val v = DisplayTarget.Virtual(7)
        val edit = uiNode(2, null, cls = "android.widget.EditText", b = Bounds(100, 600, 900, 700)) { it.copy(editable = true) }
        val screen = FakeScreen(v, mutableListOf(snap("屏", edit, target = v)))
        val r = tools().getValue("input_text").run(FakeContext(screen), json { put("text", "你好"); put("node_id", 2); put("replace", false) })
        assertFalse(r.isError, text(r))
        assertEquals(
            listOf(ScreenAction.Tap(500, 650), ScreenAction.InputText("你好", null, false)),
            screen.actions,
        )
    }

    @Test
    fun `主屏输入文字带节点`() = runTest {
        val edit = uiNode(2, null, cls = "android.widget.EditText") { it.copy(editable = true) }
        val screen = FakeScreen(reads = mutableListOf(snap("屏", edit)))
        tools().getValue("input_text").run(FakeContext(screen), json { put("text", "abc"); put("node_id", 2) })
        assertEquals(listOf<ScreenAction>(ScreenAction.InputText("abc", 2, true)), screen.actions)
    }

    @Test
    fun `虚拟屏滚动换成滑动`() = runTest {
        val v = DisplayTarget.Virtual(3)
        val screen = FakeScreen(v, mutableListOf(snap("屏", row, target = v)))
        tools().getValue("scroll").run(FakeContext(screen), json { put("direction", "down") })
        val swipe = screen.actions.single() as ScreenAction.Swipe
        assertEquals(540, swipe.fromX)
        assertTrue(swipe.fromY > swipe.toY, "往下看内容，手指应该往上划")
    }

    @Test
    fun `主屏滚动交给执行器`() = runTest {
        val screen = FakeScreen(reads = mutableListOf(snap("屏", row)))
        tools().getValue("scroll").run(FakeContext(screen), json { put("direction", "up") })
        assertEquals(listOf<ScreenAction>(ScreenAction.Scroll(com.konglong.kbot.core.screen.ScrollDirection.UP, null)), screen.actions)
    }

    @Test
    fun `敏感操作被拒绝就不执行`() = runTest {
        val screen = FakeScreen(reads = mutableListOf(snap("屏", row)))
        val ctx = FakeContext(screen, ConfirmationDecision.DENIED)
        val classifier = SensitivityClassifier { _, _ -> Sensitivity(SensitiveKind.PAYMENT, "要付款") }
        val r = tools(classifier).getValue("tap").run(ctx, json { put("node_id", 1) })
        assertTrue(r.isError)
        assertTrue(text(r).contains("用户拒绝了"))
        assertTrue(screen.actions.isEmpty())
        assertEquals(1, ctx.asked.size)
        assertEquals(SensitiveKind.PAYMENT, ctx.asked[0].kind)
        assertEquals("s1", ctx.asked[0].sessionId)
        assertEquals("要付款", ctx.asked[0].summary)
    }

    @Test
    fun `敏感操作同意后执行`() = runTest {
        val screen = FakeScreen(reads = mutableListOf(snap("屏", row)))
        val ctx = FakeContext(screen, ConfirmationDecision.APPROVED)
        val classifier = SensitivityClassifier { _, _ -> Sensitivity(SensitiveKind.DELETE, "要删除") }
        val r = tools(classifier).getValue("tap").run(ctx, json { put("node_id", 1) })
        assertFalse(r.isError)
        assertEquals(1, screen.actions.size)
        assertEquals(1, ctx.asked.size)
    }

    @Test
    fun `非敏感操作不弹确认`() = runTest {
        val screen = FakeScreen(reads = mutableListOf(snap("屏", row)))
        val ctx = FakeContext(screen, ConfirmationDecision.DENIED)
        val r = tools().getValue("press_back").run(ctx)
        assertFalse(r.isError)
        assertTrue(ctx.asked.isEmpty())
    }

    @Test
    fun `用真实分类器拦住点击支付`() = runTest {
        val pay = button(1, "立即支付")
        val screen = FakeScreen(reads = mutableListOf(snap("屏", pay)))
        val ctx = FakeContext(screen, ConfirmationDecision.DENIED)
        val r = tools(DefaultSensitivityClassifier()).getValue("tap").run(ctx, json { put("node_id", 1) })
        assertTrue(r.isError)
        assertEquals(SensitiveKind.PAYMENT, ctx.asked.single().kind)
        assertTrue(screen.actions.isEmpty())
    }

    @Test
    fun `node_id 不存在返回错误`() = runTest {
        val screen = FakeScreen(reads = mutableListOf(snap("屏", row)))
        val r = tools().getValue("tap").run(FakeContext(screen), json { put("node_id", 99) })
        assertTrue(r.isError)
        assertTrue(text(r).contains("read_screen"))
        assertTrue(screen.actions.isEmpty())
    }

    @Test
    fun `缺参数返回错误而不是抛异常`() = runTest {
        val screen = FakeScreen(reads = mutableListOf(snap("屏", row)))
        val ctx = FakeContext(screen)
        val t = tools()
        assertTrue(t.getValue("tap").run(ctx).isError)
        assertTrue(t.getValue("tap").run(ctx, json { put("x", 5) }).isError)
        assertTrue(t.getValue("input_text").run(ctx).isError)
        assertTrue(t.getValue("scroll").run(ctx, json { put("direction", "sideways") }).isError)
        assertTrue(t.getValue("swipe").run(ctx, json { put("from_x", 1) }).isError)
        assertTrue(t.getValue("open_app").run(ctx, json { put("package_name", " ") }).isError)
    }

    @Test
    fun `参数是字符串形式的数字也能解析`() = runTest {
        val screen = FakeScreen(reads = mutableListOf(snap("屏", row)))
        tools().getValue("tap").run(FakeContext(screen), json { put("x", "10"); put("y", 20.0) })
        assertEquals(listOf<ScreenAction>(ScreenAction.Tap(10, 20)), screen.actions)
    }

    @Test
    fun `执行器失败时返回错误和原因`() = runTest {
        val screen = FakeScreen(reads = mutableListOf(snap("屏", row)))
        screen.outcome = ActionOutcome(false, "手势被取消")
        val r = tools().getValue("tap").run(FakeContext(screen), json { put("node_id", 1) })
        assertTrue(r.isError)
        assertTrue(text(r).contains("手势被取消"))
    }

    @Test
    fun `读屏抛异常变成错误结果`() = runTest {
        val screen = FakeScreen(reads = mutableListOf(snap("屏", row)))
        screen.readError = IllegalStateException("无障碍服务未开启")
        val r = tools().getValue("read_screen").run(FakeContext(screen))
        assertTrue(r.isError)
        assertTrue(text(r).contains("无障碍服务未开启"))
    }

    @Test
    fun `动作成功但事后读屏失败仍告知已执行`() = runTest {
        val screen = FakeScreen(reads = mutableListOf(snap("屏", row)))
        val ctx = FakeContext(screen)
        val t = tools()
        t.getValue("read_screen").run(ctx)
        screen.readError = IllegalStateException("读不到")
        val r = t.getValue("press_back").run(ctx)
        assertFalse(r.isError)
        assertTrue(text(r).contains("已执行，但重新读屏失败"))
    }

    @Test
    fun `截屏返回图片块`() = runTest {
        val screen = FakeScreen(reads = mutableListOf(snap("屏", row)))
        val r = tools().getValue("take_screenshot").run(FakeContext(screen))
        assertFalse(r.isError)
        val img = r.content.filterIsInstance<ContentBlock.Image>().single()
        assertEquals("image/jpeg", img.mediaType)
        assertEquals("AQID", img.base64)
    }

    @Test
    fun `截屏失败返回错误`() = runTest {
        val screen = FakeScreen(reads = mutableListOf(snap("屏", row)))
        screen.shot = null
        val r = tools().getValue("take_screenshot").run(FakeContext(screen))
        assertTrue(r.isError)
        assertIs<ContentBlock.Text>(r.content.single())
    }

    @Test
    fun `打开应用和长按`() = runTest {
        val screen = FakeScreen(reads = mutableListOf(snap("屏", row)))
        val ctx = FakeContext(screen)
        val t = tools()
        t.getValue("open_app").run(ctx, json { put("package_name", "com.android.settings") })
        t.getValue("long_press").run(ctx, json { put("node_id", 1); put("duration_ms", 1000) })
        assertEquals(
            listOf(ScreenAction.LaunchApp("com.android.settings"), ScreenAction.LongPress(540, 300, 1000)),
            screen.actions,
        )
    }

    // ---- 批准之后再读一次屏 ----

    private fun checkout(vararg details: String) = snapshotOf(
        button(1, "立即支付"),
        *details.mapIndexed { i, text -> uiNode(i + 2, text) }.toTypedArray(),
    )

    private suspend fun approvePayment(vararg reads: ScreenSnapshot): Pair<ToolResult, FakeScreen> {
        val screen = FakeScreen(reads = reads.toMutableList())
        val ctx = FakeContext(screen, ConfirmationDecision.APPROVED)
        val r = tools(DefaultSensitivityClassifier()).getValue("tap").run(ctx, json { put("node_id", 1) })
        assertEquals(1, ctx.asked.size)
        return r to screen
    }

    @Test
    fun `等确认时金额变了而按钮没变，批准也不执行`() = runTest {
        val (r, screen) = approvePayment(checkout("应付 ¥10.00"), checkout("应付 ¥1000.00"))
        assertTrue(r.isError)
        assertTrue("没有执行" in text(r))
        assertTrue(screen.actions.isEmpty())
    }

    @Test
    fun `刚点完同意时通知栏还盖着，收起来后照常执行`() = runTest {
        val asked = checkout("应付 ¥10.00")
        val covered = snapshotOf(uiNode(0, "通知"), button(1, "清除全部"), uiNode(2, "应付 ¥10.00"))
        val (r, screen) = approvePayment(asked, covered, covered, asked)
        assertFalse(r.isError, text(r))
        assertEquals(listOf<ScreenAction>(ScreenAction.TapNode(1)), screen.actions)
    }

    @Test
    fun `只是倒计时在跳，批准后照常执行`() = runTest {
        val (r, screen) = approvePayment(checkout("应付 ¥10.00", "剩余 14:59"), checkout("应付 ¥10.00", "剩余 14:41"))
        assertFalse(r.isError, text(r))
        assertEquals(1, screen.actions.size)
    }

    @Test
    fun `虚拟屏上按批准后的最新位置点`() = runTest {
        val virtual = DisplayTarget.Virtual(7)
        fun page(amount: String) = snapshotOf(button(1, "立即支付"), uiNode(2, amount), target = virtual)
        val screen = FakeScreen(virtual, mutableListOf(page("应付 ¥10.00"), page("应付 ¥1000.00")))
        val r = tools(DefaultSensitivityClassifier()).getValue("tap").run(FakeContext(screen), json { put("node_id", 1) })
        assertTrue(r.isError)
        assertTrue(screen.actions.isEmpty())
    }
}
