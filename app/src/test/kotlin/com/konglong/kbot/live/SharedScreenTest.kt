package com.konglong.kbot.live

import com.konglong.kbot.core.confirm.*
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.realtime.*
import com.konglong.kbot.core.screen.*
import com.konglong.kbot.core.tool.*
import com.konglong.kbot.core.tools.phone.DefaultSensitivityClassifier
import com.konglong.kbot.core.tools.phone.PhoneTools
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

/** 云端通话里的手机工具：用真的工具、分类器和过滤器，只把手机换成假的。 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedScreenTest {
    private val own = "com.konglong.kbot"
    private val seen = SeenScreen()
    private val consent = ScreenShareConsent.grantForCurrentCall()
    private val done = mutableListOf<ScreenAction>()
    private var clockText = 0
    private var foreground = page("com.example.album", button(1, "打开相册"), button(2, "删除"))
    private var locked = false
    private var decision: suspend () -> ConfirmationDecision = { ConfirmationDecision.DENIED }
    private var asked = 0

    private fun button(id: Int, text: String) =
        UiNode(id, null, "android.widget.Button", text = text, bounds = Bounds(0, id * 100, 400, id * 100 + 80), clickable = true)
    private fun page(pkg: String, vararg nodes: UiNode) = ScreenSnapshot(DisplayTarget.Main, pkg, 400, 800, nodes.toList(), "RAW", 0)

    private val surface = object : ShareSurface {
        override fun locked() = this@SharedScreenTest.locked
        override fun canOperate(pkg: String?) = !locked() && pkg != own
        override fun canFrame(pkg: String?) = canOperate(pkg)
    }
    private val phone = object : ScreenController {
        override val target = DisplayTarget.Main
        // 每次读屏时钟都在走：屏幕永远在变，但和要点的控件无关
        override suspend fun read() = foreground.copy(nodes = foreground.nodes +
            UiNode(90, null, "TextView", text = "第 ${clockText++} 秒", bounds = Bounds(0, 700, 400, 720)))
        override suspend fun perform(action: ScreenAction): ActionOutcome { done += action; return ActionOutcome(true) }
        override suspend fun screenshot(): Screenshot? = null
    }
    private val tools = ToolRegistry(PhoneTools.create(DefaultSensitivityClassifier(), own))

    private suspend fun call(name: String, vararg args: Pair<String, JsonElement>): ToolResult {
        val shared = SharedScreen(phone, surface, consent, seen)
        val result = tools[name]!!.execute(ToolCall("c", name, JsonObject(args.toMap())), object : ToolContext {
            override val sessionId = "call"
            override val botId = "call"
            override val confirmations = ConfirmationGate { asked++; decision() }
            override suspend fun screen() = shared
        })
        shared.shown(text(result))
        return result
    }
    private fun text(r: ToolResult) = (r.content.first() as ContentBlock.Text).text
    private val one = "node_id" to JsonPrimitive(1)
    private val delete = "node_id" to JsonPrimitive(2)

    @Test fun `屏幕一直在动也能读屏、连续操作`() = runTest {
        assertTrue("打开相册" in text(call("read_screen")))
        repeat(3) { assertFalse(call("tap", one).isError) }
        assertEquals(List(3) { ScreenAction.TapNode(1) }, done.toList<ScreenAction>())
        assertEquals(0, asked)
    }

    @Test fun `模型没看过屏幕就不能点`() = runTest {
        val r = call("tap", one)
        assertTrue(r.isError)
        assertTrue("read_screen" in text(r))
        assertTrue(done.isEmpty())
    }

    @Test fun `敏感操作批准后真的执行，拒绝就不执行`() = runTest {
        call("read_screen")
        assertTrue(call("tap", delete).isError)
        assertTrue(done.isEmpty())
        decision = { ConfirmationDecision.APPROVED }
        assertFalse(call("tap", delete).isError)
        assertEquals<List<ScreenAction>>(listOf(ScreenAction.TapNode(2)), done)
        assertEquals(2, asked)
    }

    @Test fun `等确认的时候页面变了，批准也不执行`() = runTest {
        call("read_screen")
        for (now in listOf(
            page("com.example.album", button(1, "打开相册"), button(2, "删除全部")),
            page("com.example.mail", button(1, "打开相册"), button(2, "删除")),
            page(own, button(2, "删除")),
        )) {
            foreground = page("com.example.album", button(1, "打开相册"), button(2, "删除"))
            decision = { foreground = now; ConfirmationDecision.APPROVED }
            assertTrue(call("tap", delete).isError, now.toString())
        }
        assertEquals(3, asked)
        assertTrue(done.isEmpty())
    }

    private fun label(id: Int, text: String) =
        UiNode(id, null, "TextView", text = text, bounds = Bounds(0, id * 100, 400, id * 100 + 80))
    private fun checkout(vararg details: String) = page("com.example.shop",
        *details.mapIndexed { i, text -> label(10 + i, text) }.toTypedArray(), button(2, "立即支付"))

    @Test fun `等确认时金额变了而按钮没变，批准也不执行`() = runTest {
        foreground = checkout("应付 ¥10.00")
        call("read_screen")
        decision = { foreground = checkout("应付 ¥1000.00"); ConfirmationDecision.APPROVED }
        val result = call("tap", delete)
        assertTrue(result.isError)
        assertTrue("页面内容变了" in text(result))
        assertTrue(done.isEmpty())
    }

    @Test fun `发给模型时打过码的收款号码换了，也算页面变了`() = runTest {
        foreground = checkout("收款人 13800001111")
        assertFalse("13800001111" in text(call("read_screen")))
        decision = { foreground = checkout("收款人 13900002222"); ConfirmationDecision.APPROVED }
        assertTrue(call("tap", delete).isError)
        assertTrue(done.isEmpty())
    }

    @Test fun `只是倒计时和时钟在跳，批准后照常执行`() = runTest {
        foreground = checkout("应付 ¥10.00", "剩余 14:59", "00时14分59秒后关闭")
        call("read_screen")
        decision = {
            foreground = checkout("应付 ¥10.00", "剩余 14:12", "00时13分05秒后关闭")
            ConfirmationDecision.APPROVED
        }
        assertFalse(call("tap", delete).isError)
        assertEquals<List<ScreenAction>>(listOf(ScreenAction.TapNode(2)), done)
    }

    @Test fun `控件在模型看过之后变了就拒绝，盲目重试也不行，重新读屏后才可以`() = runTest {
        call("read_screen")
        foreground = page("com.example.album", button(1, "上传全部照片"))
        repeat(2) { assertTrue(call("tap", one).isError) }
        assertTrue(done.isEmpty())
        call("read_screen")
        assertFalse(call("tap", one).isError)
    }

    @Test fun `看不了 kbot 自己和银行页面，锁屏什么都不做`() = runTest {
        call("read_screen")
        foreground = page(own, button(1, "打开相册"))
        assertTrue(call("read_screen").isError)
        assertTrue(call("tap", one).isError)
        assertTrue(call("press_back").isError)
        foreground = page("com.icbc", button(1, "打开相册"))
        assertTrue(call("read_screen").isError)
        locked = true
        assertTrue(call("go_home").isError)
        assertTrue(done.isEmpty())
    }

    @Test fun `有输入框的页面能输入，原来的内容不给模型`() = runTest {
        foreground = page("com.example.notes", UiNode(1, null, "EditText", text = "我的草稿", bounds = Bounds(0, 0, 400, 80), editable = true, focused = true))
        assertFalse("我的草稿" in text(call("read_screen")))
        assertFalse(call("input_text", one, "text" to JsonPrimitive("你好")).isError)
        assertEquals<List<ScreenAction>>(listOf(ScreenAction.InputText("你好", 1)), done)
    }

    @Test fun `从 kbot 页面可以直接打开别的应用，但打不开 kbot 自己`() = runTest {
        foreground = page(own)
        call("open_app", "package_name" to JsonPrimitive("设置"))
        assertTrue(call("open_app", "package_name" to JsonPrimitive(own)).isError)
        assertEquals<List<ScreenAction>>(listOf(ScreenAction.LaunchApp("设置")), done)
    }

    @Test fun `停止共享后不能再读和操作`() = runTest {
        call("read_screen")
        consent.revoke()
        assertTrue(call("read_screen").isError)
        assertTrue(call("go_home").isError)
        assertTrue(done.isEmpty())
    }
}
