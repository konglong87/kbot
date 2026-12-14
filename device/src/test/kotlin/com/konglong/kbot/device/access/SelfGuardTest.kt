package com.konglong.kbot.device.access

import com.konglong.kbot.core.screen.DisplayTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 安全审查 H1：读屏和手势不碰 kbot 自己的界面。 */
class SelfGuardTest {
    private val own = "com.konglong.kbot"
    private fun app(pkg: String, layer: Int, top: Int = 0, bottom: Int = 2400) = SelfGuard.Win(true, layer, 0, top, 1080, bottom, pkg)
    private fun overlay(layer: Int) = SelfGuard.Win(false, layer, 900, 800, 1080, 1000, own)

    @Test
    fun `kbot 的应用窗口在前台时，读屏不交出内容`() {
        assertTrue(SelfGuard.ownAppShown(listOf(app(own, 2)), own))
        val s = SelfGuard.selfSnapshot(DisplayTarget.Main, own, 1080, 2400, 0)
        assertTrue(s.nodes.isEmpty())
        assertEquals(own, s.packageName)
    }

    @Test
    fun `只有自家悬浮层时不算 kbot 在前台`() {
        assertFalse(SelfGuard.ownAppShown(listOf(overlay(5), app("com.android.settings", 1)), own))
    }

    @Test
    fun `落在 kbot 应用窗口上的点被识别，落在别的应用或悬浮层上不算`() {
        val wins = listOf(app("com.android.settings", 1), app(own, 3, top = 1500, bottom = 2400), overlay(9))
        assertTrue(SelfGuard.touchesOwnApp(wins, 500, 2000, own))      // kbot 的弹窗区域
        assertFalse(SelfGuard.touchesOwnApp(wins, 500, 500, own))      // 设置应用
        assertFalse(SelfGuard.touchesOwnApp(wins, 950, 900, own))      // 悬浮球：由让位逻辑处理
    }
}
