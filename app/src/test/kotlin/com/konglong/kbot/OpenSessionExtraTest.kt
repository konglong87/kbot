package com.konglong.kbot

import com.konglong.kbot.automation.AutomationModule
import kotlin.test.Test
import kotlin.test.assertEquals

/** 通知（:automation）和悬浮球都靠这个 extra 直达 session，两边必须一致。 */
class OpenSessionExtraTest {
    @Test
    fun `通知用的 extra 和 MainActivity 认的一致`() {
        assertEquals(MainActivity.EXTRA_SESSION_ID, AutomationModule.EXTRA_SESSION_ID)
    }
}
