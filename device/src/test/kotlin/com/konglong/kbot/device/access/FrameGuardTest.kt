package com.konglong.kbot.device.access

import com.konglong.kbot.device.access.FrameGuard.Bars
import com.konglong.kbot.device.access.FrameGuard.Kind
import com.konglong.kbot.device.access.FrameGuard.Win
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 画面发到云端之前，屏幕上不能盖着别的内容。 */
class FrameGuardTest {
    private val app = Win(Kind.APPLICATION, 0, 0, 1080, 2400)
    private val status = Win(Kind.SYSTEM, 0, 0, 1080, 80)
    private val nav = Win(Kind.SYSTEM, 0, 2270, 1080, 2400)
    private fun clear(vararg extra: Win) =
        FrameGuard.clear(listOf(app, status, nav, *extra), 1080, 2400, Bars(16, 96, 16, 146), 216)

    @Test fun `只有应用和状态栏导航栏时可以发`() = assertTrue(clear())

    @Test fun `顶部弹出的通知、别的应用的悬浮窗、输入法都不行`() {
        assertFalse(clear(Win(Kind.SYSTEM, 20, 60, 1060, 340)))
        assertFalse(clear(Win(Kind.SYSTEM, 0, 0, 1080, 300)))
        assertFalse(clear(Win(Kind.SYSTEM, 800, 900, 1000, 1100)))
        assertFalse(clear(Win(Kind.KEYBOARD, 0, 1500, 1080, 2400)))
    }

    @Test fun `悬浮球可以，进度条和确认卡片不行`() {
        assertTrue(clear(Win(Kind.OVERLAY, 920, 900, 1076, 1056)))
        assertFalse(clear(Win(Kind.OVERLAY, 200, 110, 880, 200)))
        assertFalse(clear(Win(Kind.OVERLAY, 48, 900, 1032, 1400)))
    }

    @Test fun `收到通知后先停十秒`() {
        assertTrue(FrameGuard.quiet(null, 5))
        assertFalse(FrameGuard.quiet(1_000, 10_999))
        assertTrue(FrameGuard.quiet(1_000, 11_000))
    }
}
