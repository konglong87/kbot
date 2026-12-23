package com.konglong.kbot.live

import com.konglong.kbot.core.realtime.*
import com.konglong.kbot.core.screen.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class ScreenStreamTest {
    private val changes = MutableStateFlow(0L)
    private val seen = SeenScreen()
    private var page = page("相册")
    private var frameOk = true
    private var duringShot: () -> Unit = {}
    private var shots = 0
    private var shotMillis = 0L
    private val contexts = mutableListOf<String>()
    private val frames = mutableListOf<ByteArray>()
    private var invalidated = 0

    private fun page(text: String, pkg: String = "com.example") = ScreenSnapshot(DisplayTarget.Main, pkg, 400, 800,
        listOf(UiNode(1, null, "Button", text = text, bounds = Bounds(0, 0, 100, 50), clickable = true)), "", 0)

    private val surface = object : ShareSurface {
        override fun locked() = false
        override fun canOperate(pkg: String?) = true
        override fun canFrame(pkg: String?) = frameOk
    }
    private val transport = object : RealtimeCallSession {
        override val capabilities = RealtimeCallCapabilities(true, true, true, true, true)
        override suspend fun run(runtime: RealtimeCallRuntime, report: (CallPhase) -> Unit) = Unit
        override fun invalidateScreen() { invalidated++ }
        override fun sendVisualFrame(jpeg: ByteArray) { frames += jpeg }
        override fun sendScreenContext(revision: Long, text: String) { contexts += text }
        override fun setScreenContextDeliveredListener(listener: (Long) -> Unit) = Unit
        override fun close() = Unit
    }

    private fun TestScope.start() = backgroundScope.launch {
        ScreenStream(changes, { true }, { page }, {
            delay(shotMillis)
            duringShot()
            val n = (++shots).toByte()
            Screenshot("image/jpeg", byteArrayOf(0xff.toByte(), 0xd8.toByte(), n, 0xff.toByte(), 0xd9.toByte()), 1, 1)
        }, surface, ScreenShareConsent.grantForCurrentCall(), seen, { testScheduler.currentTime }, {}).run(transport)
    }

    @Test fun `页面安静时发摘要和画面，内容没变不重发摘要`() = runTest {
        start(); advanceTimeBy(500)
        assertEquals(1, contexts.size); assertEquals(1, frames.size)
        changes.value++; advanceTimeBy(2_000)
        assertEquals(1, contexts.size)
        page = page("相册详情"); changes.value++; advanceTimeBy(2_000)
        assertEquals(2, contexts.size)
    }

    @Test fun `页面一直在动，摘要照样更新，画面不发`() = runTest {
        shotMillis = 150 // 截一张要的时间里屏幕已经变了
        start()
        repeat(40) { page = page("第 $it 张"); changes.value++; advanceTimeBy(100) }
        assertTrue(contexts.size >= 5, "只更新了 ${contexts.size} 次")
        assertTrue(frames.isEmpty())
    }

    @Test fun `弹出通知时不截屏，截屏中途弹出的那一张丢掉`() = runTest {
        frameOk = false
        start(); advanceTimeBy(2_000)
        assertEquals(1, contexts.size); assertEquals(0, shots)
        frameOk = true
        duringShot = { frameOk = false }
        changes.value++; advanceTimeBy(2_000)
        assertEquals(1, shots)
        assertTrue(frames.isEmpty())
    }

    @Test fun `切到敏感应用，没发出去的内容作废`() = runTest {
        start(); advanceTimeBy(500)
        page = page("首页", "com.icbc"); changes.value++; advanceTimeBy(2_000)
        assertEquals(1, invalidated); assertEquals(1, contexts.size); assertEquals(1, frames.size)
    }
}
