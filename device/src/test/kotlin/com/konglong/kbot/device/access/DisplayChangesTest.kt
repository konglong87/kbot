package com.konglong.kbot.device.access

import kotlin.test.Test
import kotlin.test.assertEquals

class DisplayChangesTest {
    private val changes = DisplayChanges("com.konglong.kbot")

    @Test fun `各块屏分开数，分不清的算主屏`() {
        changes.record(7, "com.example")
        changes.record(0, "com.example")
        changes.record(null, "com.example")
        changes.record(-1, null)
        assertEquals(1, changes.of(7).value)
        assertEquals(3, changes.of(0).value)
        assertEquals(0, changes.of(9).value)
    }

    @Test fun `kbot 自己的悬浮条和状态栏不算`() {
        changes.record(0, "com.konglong.kbot")
        changes.record(0, "com.android.systemui")
        assertEquals(0, changes.of(0).value)
    }
}
