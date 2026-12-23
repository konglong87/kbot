package com.konglong.kbot.live

import android.app.Activity
import android.os.Looper
import com.konglong.kbot.core.live.*
import com.konglong.kbot.core.event.FlowEventBus
import com.konglong.kbot.core.screen.*
import com.konglong.kbot.core.tool.ToolRegistry
import com.konglong.kbot.device.DeviceModule
import kotlinx.coroutines.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LiveHostTest {
    private val app = RuntimeEnvironment.getApplication()
    private val host = LiveHost(app, FifoDisplayArbiter(), { _, _ -> null },
        DeviceModule(app, CoroutineScope(SupervisorJob() + Dispatchers.Main), FlowEventBus()) {},
        { error("这个测试不碰屏幕") }, ToolRegistry(emptyList()))

    private fun dial() = host.startCloudCall(CloudRoute.DIRECT, "ws-test", "st-fixture", shareScreen = false)
        .also { shadowOf(Looper.getMainLooper()).idle() }

    @Test fun `用过系统设置里的 Live 之后还能拨云端通话`() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().windowFocusChanged(true).get()
        CoroutineScope(Dispatchers.Main.immediate).launch { host.open(activity, mic = false, mode = VoiceMode.SYSTEM) }
        shadowOf(Looper.getMainLooper()).idle()
        // 没有无障碍服务，这次 Live 开始后马上就结束了
        assertEquals("无法显示 Live 胶囊，请检查无障碍服务。", host.notice.value)
        assertTrue(dial())
        host.end()
    }

    @Test fun `拨不出去时说明原因`() {
        assertTrue(dial())
        assertNull(host.cloudProblem.value)
        assertFalse(dial())
        assertNotNull(host.cloudProblem.value)
        host.end()
    }
}
