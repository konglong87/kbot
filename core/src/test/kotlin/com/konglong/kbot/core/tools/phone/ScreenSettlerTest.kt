package com.konglong.kbot.core.tools.phone

import com.konglong.kbot.core.confirm.ConfirmationDecision
import com.konglong.kbot.core.confirm.ConfirmationGate
import com.konglong.kbot.core.metrics.ActionProbe
import com.konglong.kbot.core.metrics.SettledBy
import com.konglong.kbot.core.metrics.ToolTiming
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.screen.*
import com.konglong.kbot.core.tool.ToolCall
import com.konglong.kbot.core.tool.ToolContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 动作之后等多久。原来固定要 1000 到 1400 毫秒，打开应用再加 800。 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScreenSettlerTest {
    private val events = MutableStateFlow(0L)
    private var page = page("旧页面")
    private var top = "com.example"
    private var hasEvents = true
    private var readError = false
    /** 动作派发后手机上接着发生的事。 */
    private var after: suspend CoroutineScope.() -> Unit = {}

    private fun page(text: String, pkg: String = "com.example", vararg nodes: UiNode) =
        snapshotOf(button(1, "打开"), *nodes, pkg = pkg, text = text)

    private fun show(next: ScreenSnapshot) { page = next; top = next.packageName!!; events.value++ }

    private fun TestScope.phone() = object : ScreenController {
        override val target = DisplayTarget.Main
        override suspend fun read(): ScreenSnapshot { check(!readError) { "读不到" }; return page }
        override suspend fun perform(action: ScreenAction): ActionOutcome { backgroundScope.launch { after() }; return ActionOutcome(true) }
        override suspend fun screenshot(): Screenshot? = null
        override fun watch() = if (!hasEvents) null else object : ScreenWatch {
            override val changes = events
            override fun foreground() = top
        }
    }

    private suspend fun TestScope.act(tool: String, input: Pair<String, Any>): Pair<ToolTiming, String> {
        val controller = phone()
        val context = object : ToolContext {
            override val sessionId = "s"
            override val botId = "b"
            override val confirmations = ConfirmationGate { ConfirmationDecision.APPROVED }
            override suspend fun screen() = controller
        }
        val probe = ActionProbe { currentTime }
        val args = buildJsonObject { input.second.let { if (it is Int) put(input.first, it) else put(input.first, it as String) } }
        val result = withContext(probe) {
            PhoneTools.create({ _, _ -> null }, PhoneToolConfig()).first { it.spec.name == tool }.execute(ToolCall("t", tool, args), context)
        }
        return probe.finish(tool) to (result.content.first() as ContentBlock.Text).text
    }
    private suspend fun TestScope.tap() = act("tap", "node_id" to 1)

    @Test fun `页面变完安静下来就返回，不等满固定时间`() = runTest {
        after = { delay(80); events.value++; delay(120); show(page("新页面")); delay(100); events.value++ }
        val (time, text) = tap()
        assertTrue("新页面" in text)
        assertEquals(SettledBy.EVENT, time.settledBy)
        assertEquals(80, time.firstChangeMs)
        assertEquals(500, time.settleMs) // 最后一次动静在 300 毫秒，再安静 200 毫秒
    }

    @Test fun `只有水波纹和时钟在动，内容没变，就等到固定时间`() = runTest {
        page = page("旧页面 10:01")
        after = { delay(50); events.value++; delay(300); show(page("旧页面 10:02")) }
        val (time, _) = tap()
        assertEquals(SettledBy.FIXED, time.settledBy)
        assertEquals(1_000, time.settleMs)
    }

    @Test fun `晚到的变化不会漏掉`() = runTest {
        after = { delay(50); events.value++; delay(600); show(page("新页面")) }
        val (time, text) = tap()
        assertTrue("新页面" in text)
        assertEquals(850, time.settleMs)
    }

    @Test fun `还在加载的页面不提前交给模型`() = runTest {
        after = {
            delay(100); show(page("加载", nodes = arrayOf(uiNode(2, "加载中…"))))
            delay(500); show(page("内容出来了"))
        }
        val (time, text) = tap()
        assertTrue("内容出来了" in text)
        assertEquals(800, time.settleMs)
    }

    @Test fun `完全没反应、收不到事件、一直在动，都不比原来慢`() = runTest {
        assertEquals(1_000, tap().first.settleMs)
        hasEvents = false
        val (blind, _) = tap()
        assertEquals(1_000, blind.settleMs)
        assertEquals(SettledBy.FIXED, blind.settledBy)
        hasEvents = true
        after = { var n = 0; while (true) { delay(50); show(page("第 ${n++} 帧画面")) } }
        assertTrue(tap().first.settleMs!! <= 1_400)
    }

    @Test fun `切换页面的瞬间读不到，等下一个事件再读`() = runTest {
        after = { delay(50); readError = true; events.value++; delay(400); readError = false; show(page("新页面")) }
        val (time, text) = tap()
        assertTrue("新页面" in text)
        assertEquals(650, time.settleMs)
    }

    @Test fun `打开应用要等到前台换了应用`() = runTest {
        after = {
            delay(100); show(page("桌面图标动了一下"))
            delay(700); show(page("首页", pkg = "com.example.shop"))
        }
        val (time, text) = act("open_app", "package_name" to "com.example.shop")
        assertTrue("首页" in text)
        assertEquals(1_200, time.settleMs) // 800 毫秒时换了应用，再安静 400 毫秒；原来要 1800
        assertEquals(SettledBy.EVENT, time.settledBy)
    }

    @Test fun `要打开的应用已经在前台时，和原来一样久`() = runTest {
        assertEquals(1_800, act("open_app", "package_name" to "com.example").first.settleMs)
    }
}
