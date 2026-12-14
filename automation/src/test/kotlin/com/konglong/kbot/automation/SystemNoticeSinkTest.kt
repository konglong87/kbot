package com.konglong.kbot.automation

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.konglong.kbot.core.automation.NoticeKind
import com.konglong.kbot.core.automation.ProactiveNotice
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SystemNoticeSinkTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val nm = context.getSystemService(NotificationManager::class.java)
    private val sink = SystemNoticeSink(context)

    @Before
    fun setUp() = sink.ensureChannels()

    private fun posted(): List<Notification> = shadowOf(nm).allNotifications

    @Test
    fun `等你确认的通知：同意和拒绝都要先解锁，锁屏只显示不含内容的版本`() {
        sink.show(ProactiveNotice(NoticeKind.NEEDS_CONFIRMATION, "s1", "要转账", "给某人转 100 元", confirmationId = "req1"))
        val n = posted().single()
        assertEquals(2, n.actions.size)
        assertTrue(n.actions.all { it.isAuthenticationRequired })
        assertEquals(Notification.VISIBILITY_PRIVATE, n.visibility)
        val pub = assertNotNull(n.publicVersion)
        val text = pub.extras.getCharSequence(Notification.EXTRA_TEXT).toString() +
            pub.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
        assertFalse("转账" in text || "100" in text)
    }

    @Test
    fun `结果类通知同样是私密可见性，带不含内容的公开版本`() {
        sink.show(ProactiveNotice(NoticeKind.COMPLETED, "s2", "办完了", "快递已签收"))
        val n = posted().single()
        assertEquals(Notification.VISIBILITY_PRIVATE, n.visibility)
        val pub = assertNotNull(n.publicVersion)
        assertFalse("快递" in pub.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
    }
}
