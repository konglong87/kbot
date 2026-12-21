package com.konglong.kbot.realtime

import android.content.Intent
import android.provider.Settings
import androidx.test.platform.app.InstrumentationRegistry
import com.konglong.kbot.KbotApp
import com.konglong.kbot.core.realtime.*
import com.konglong.kbot.core.tool.ToolRegistry
import com.konglong.kbot.core.tools.phone.PhoneTools
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

/** Read-only, no network. Use only the disposable emulator with KBot accessibility explicitly enabled. */
class ScreenBridgeTest {
    @Test fun settingsToProjectionAndRealReadTool() = runBlocking {
        check(android.os.Build.MODEL.contains("sdk", true) || android.os.Build.FINGERPRINT.contains("generic"))
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KbotApp
        val container = app.container
        val device = container.device
        withTimeout(10_000) { device.accessibilityEnabled.first { it } }
        val consent = ScreenShareConsent.grantForCurrentCall()
        val registry = ToolRegistry(PhoneTools.create(device.sensitivityClassifier, app.packageName).filter { it.spec.name == "read_screen" })
        val config = RealtimeCallRequest("test", "fixture", registry.specs().map { RealtimeFunction(it.name, it.description, it.inputSchema) })
        val image = CompletableDeferred<Unit>()
        val ui = CompletableDeferred<Unit>()
        val provider = object : RealtimeCallProvider {
            override val id = "local-screen-fixture"
            override fun supports(request: RealtimeCallRequest) = true
            override fun create(request: RealtimeCallRequest) = object : RealtimeCallSession {
                override val capabilities = RealtimeCallCapabilities(true, true, true, true, true)
                private lateinit var delivered: (Long) -> Unit
                override fun setScreenContextDeliveredListener(listener: (Long) -> Unit) { delivered = listener }
                override fun invalidateScreen() = Unit
                override fun sendScreenContext(revision: Long, text: String) {
                    if ("app=com.android.settings " in text && "#" in text) {
                        delivered(revision)
                        ui.complete(Unit)
                    }
                }
                override fun sendVisualFrame(jpeg: ByteArray) {
                    if (jpeg.size in 4..190*1024 && jpeg.first() == 0xff.toByte()) image.complete(Unit)
                }
                override suspend fun run(runtime: RealtimeCallRuntime, report: (CallPhase) -> Unit) {
                    ui.await(); image.await()
                    val read = CallEvent.ToolCall("one", "r", "read_screen", "{}")
                    assertTrue(runtime.executeTool(read).contains("#"))
                    assertTrue(runtime.executeTool(read).contains("Duplicate"))
                    assertTrue(runtime.executeTool(read.copy(callId = "two", name = "tap")).contains("rejected"))
                }
                override fun close() = Unit
            }
        }
        try {
            withContext(Dispatchers.Main) {
                device.observeScreenContext(true)
                app.startActivity(Intent(Settings.ACTION_DISPLAY_SETTINGS).setPackage("com.android.settings").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            delay(1_500)
            withTimeout(15_000) {
                container.live.runCloudConnections(provider, { config }, registry, "screen-fixture", consent) {
                    android.util.Log.d("KBotScreenTest", it)
                }
            }
        } finally {
            consent.revoke()
            withContext(Dispatchers.Main) { device.observeScreenContext(false) }
        }
    }
}
