package com.konglong.kbot.device.bubble

import android.accessibilityservice.AccessibilityService
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.test.core.app.ApplicationProvider
import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.session.SessionState
import kotlinx.coroutines.flow.MutableStateFlow
import com.konglong.kbot.device.R
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 一个空的无障碍服务，只用来给悬浮球一个 Context。 */
class BubbleTestService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BubbleControllerTest {
    private lateinit var service: BubbleTestService
    private lateinit var controller: BubbleController
    private lateinit var settings: BubbleSettings
    private val sessions = MutableStateFlow<List<BubbleSession>>(emptyList())
    private lateinit var bridge: FakeBridge
    private val avatar = Avatar.Emoji("🙂", 0xFF2196F3)

    @Before
    fun setUp() {
        settings = BubbleSettings.get(ApplicationProvider.getApplicationContext())
        settings.setEnabled(true)
        settings.dockRight = true
        settings.yFraction = 0.35f
        service = Robolectric.setupService(BubbleTestService::class.java)
        bridge = FakeBridge(sessions)
        BubbleHub.bridge.value = bridge
        controller = BubbleController(service)
        controller.start()
        idle()
    }

    @After
    fun tearDown() {
        controller.dispose()
        BubbleHub.bridge.value = null
        sessions.value = emptyList()
    }

    private fun idle() = ShadowLooper.idleMainLooper()

    private fun windowRoot(): View {
        val wm = service.getSystemService(WindowManager::class.java)
        val sh = shadowOf(wm)
        val views = sh.javaClass.getMethod("getViews").invoke(sh) as List<*>
        return views.filterIsInstance<View>().first()
    }

    private fun params() = windowRoot().layoutParams as WindowManager.LayoutParams

    private fun find(v: View, pred: (View) -> Boolean): View? {
        if (pred(v)) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i), pred)?.let { return it }
        return null
    }

    private fun ball(): View {
        val desc = service.getString(R.string.bubble_a11y_ball)
        return assertNotNull(find(windowRoot()) { it.contentDescription == desc })
    }

    private fun panelShown() = find(windowRoot()) { it is BubblePanel } != null

    private fun touch(view: View, action: Int, x: Float, y: Float, downTime: Long = 0L): Boolean {
        val e = MotionEvent.obtain(downTime, downTime + 10, action, x, y, 0)
        return view.dispatchTouchEvent(e).also { e.recycle() }
    }

    private fun session(state: SessionState, id: String = "s1") = BubbleSession(id, "小满", avatar, "标题", state, "")

    private fun screenWidth() = service.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds.width()

    @Test
    fun `拖动球：窗口跟着手指走，松手贴到左边并记住位置`() {
        val b = ball()
        val startY = params().y
        assertTrue(touch(b, MotionEvent.ACTION_DOWN, 100f, 100f))
        touch(b, MotionEvent.ACTION_MOVE, 60f, 130f)
        touch(b, MotionEvent.ACTION_MOVE, -150f, 200f)
        // 手指移动 (-250, +100)，球原来在右边缘；这一步应该已经被拖到了屏幕左半边
        assertTrue(params().x < screenWidth() / 2, "拖动中窗口 x=${params().x}")
        assertEquals(startY + 100, params().y)
        touch(b, MotionEvent.ACTION_UP, -150f, 200f)
        idle()
        assertFalse(panelShown(), "拖动不能当成点击展开面板")
        assertFalse(settings.dockRight)
        assertEquals(startY + 100, params().y)
        assertTrue(params().x <= 40, "松手后贴左边，x=${params().x}")
    }

    @Test
    fun `拖动时球不会被拖出屏幕`() {
        val b = ball()
        touch(b, MotionEvent.ACTION_DOWN, 100f, 100f)
        touch(b, MotionEvent.ACTION_MOVE, -5000f, -5000f)
        assertTrue(params().x >= 0)
        assertTrue(params().y >= 0)
        touch(b, MotionEvent.ACTION_UP, -5000f, -5000f)
    }

    @Test
    fun `拖到一半被系统取消（返回手势）也会贴边收尾，不卡在半路`() {
        val b = ball()
        touch(b, MotionEvent.ACTION_DOWN, 100f, 100f)
        touch(b, MotionEvent.ACTION_MOVE, -100f, 100f)
        touch(b, MotionEvent.ACTION_CANCEL, -100f, 100f)
        idle()
        assertFalse(settings.dockRight)
        assertTrue(params().x <= 40)
    }

    @Test
    fun `点一下球展开面板`() {
        val b = ball()
        touch(b, MotionEvent.ACTION_DOWN, 100f, 100f)
        touch(b, MotionEvent.ACTION_UP, 102f, 101f)
        idle()
        assertTrue(panelShown())
    }

    @Test
    fun `球在最边上，给它划了不接受返回手势的区域`() {
        val rects = ball().systemGestureExclusionRects
        assertEquals(1, rects.size)
        assertTrue(rects[0].width() > 0 && rects[0].height() > 0)
    }

    private fun expandPanel() {
        val b = ball()
        touch(b, MotionEvent.ACTION_DOWN, 100f, 100f)
        touch(b, MotionEvent.ACTION_UP, 100f, 100f)
        idle()
        assertTrue(panelShown())
    }

    @Test
    fun `面板展开时任务开始动手，面板自动收成球`() {
        expandPanel()
        assertEquals(Gravity.BOTTOM, params().gravity and Gravity.VERTICAL_GRAVITY_MASK)
        sessions.value = listOf(session(SessionState.RUNNING))
        idle()
        assertFalse(panelShown())
        assertNotNull(ball())
    }

    @Test
    fun `等确认时不收面板，要让用户点同意`() {
        expandPanel()
        sessions.value = listOf(session(SessionState.AWAITING_CONFIRMATION))
        idle()
        assertTrue(panelShown())
    }

    @Test
    fun `任务动手期间用户手动展开面板，贴到顶部；任务结束后回到底部`() {
        sessions.value = listOf(session(SessionState.RUNNING))
        idle()
        expandPanel()
        assertEquals(Gravity.TOP, params().gravity and Gravity.VERTICAL_GRAVITY_MASK)
        sessions.value = listOf(session(SessionState.COMPLETED))
        idle()
        assertTrue(panelShown())
        assertEquals(Gravity.BOTTOM, params().gravity and Gravity.VERTICAL_GRAVITY_MASK)
    }

    @Test
    fun `从面板发出一句话后面板收起，把屏幕让给任务`() {
        expandPanel()
        bridge.onStartNew = { sessions.value = listOf(session(SessionState.RUNNING, "new")) }
        val error = runBlocking { controller.send(BubbleTarget.NewChat(BubbleBot("b1", "小满", avatar)), "打开设置") }
        idle()
        assertNull(error)
        assertFalse(panelShown())
    }

    @Test
    fun `智能体要点的位置被面板盖住时，先收起面板`() {
        expandPanel()
        val screen = service.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        // 面板在底部居中，点它里面的一点
        controller.yieldFor(screen.width() / 2, screen.height() - 20)
        idle()
        assertFalse(panelShown())
    }

    @Test
    fun `点的位置没被面板盖住就不动它`() {
        expandPanel()
        controller.yieldFor(screenWidth() / 2, 5)
        idle()
        assertTrue(panelShown())
    }

    @Test
    fun `点的位置被收起的球盖着，短暂让触摸穿过去再恢复`() {
        val p = params()
        controller.yieldFor(p.x + 5, p.y + 5)
        assertTrue(params().flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertEquals(0, params().flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
    }
}

internal class FakeBridge(override val activeSessions: MutableStateFlow<List<BubbleSession>>) : BubbleBridge {
    override val availableBots = MutableStateFlow(listOf(BubbleBot("b1", "小满", Avatar.Emoji("🙂", 0xFF2196F3))))
    val sent = mutableListOf<Pair<String, String>>()
    val stopped = mutableListOf<String>()
    override suspend fun send(sessionId: String, text: String): Boolean { sent += sessionId to text; return true }
    var onStartNew: () -> Unit = {}
    override suspend fun startNew(botId: String, text: String): String? { sent += botId to text; onStartNew(); return "new" }
    override fun stop(sessionId: String) { stopped += sessionId }
    override fun resolveConfirmation(requestId: String, approved: Boolean) {}
    override fun openInApp(sessionId: String) {}
}
