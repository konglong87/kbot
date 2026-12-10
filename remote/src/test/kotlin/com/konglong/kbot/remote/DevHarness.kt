package com.konglong.kbot.remote

import com.konglong.kbot.core.confirm.ConfirmationDecision
import com.konglong.kbot.core.confirm.ConfirmationRequest
import com.konglong.kbot.core.confirm.SensitiveKind
import com.konglong.kbot.core.event.EventBus
import com.konglong.kbot.core.event.FlowEventBus
import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.model.Role
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.FifoDisplayArbiter
import com.konglong.kbot.core.session.DisplayMode
import com.konglong.kbot.core.session.SessionRuntime
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.core.session.UserTurn
import com.konglong.kbot.remote.api.AssetSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import kotlin.test.Test

/**
 * 开发用：在电脑上起一个带假数据的遥控服务，用浏览器预览网页，不需要手机或模拟器。
 * 平时是空测试。想用时：创建标志文件 `remote/build/dev-harness.on`，然后
 * `./gradlew :remote:testDebugUnitTest --tests '*DevHarness*'`，
 * 地址和配对码会写进 `remote/build/dev-harness.info`；删掉标志文件即退出。
 * 网页文件每次请求都从 `src/main/assets/web` 现读，改完刷新浏览器就能看到。
 */
class DevHarness {
    private val flag = File("build/dev-harness.on")

    @Test fun run() {
        if (!flag.exists()) return
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val events: EventBus = FlowEventBus()
        val bots = FakeBots(bot("b1", "小助"), bot("b2", "管家").copy(greeting = "有什么要我帮忙的？"))
        val sessions = FakeSessions()
        val messages = FakeMessages()
        val arbiter = FifoDisplayArbiter()
        val web = File("src/main/assets/web")
        val screens = FakeScreens(fakePhoneScreen())

        val runtime = object : SessionRuntime {
            val displays = HashMap<String, DisplayTarget>()
            override suspend fun send(sessionId: String, turn: UserTurn): Boolean {
                val s = sessions.get(sessionId) ?: return false
                if (s.state == SessionState.RUNNING) return false
                messages.append(sessionId, ChatMessage.user(turn.text))
                events.emit(KbotEvent.MessageAppended(sessionId, ChatMessage.user(turn.text)))
                setState(sessionId, SessionState.RUNNING)
                scope.launch {
                    val reply = "好的，我来看看。\n\n**步骤**\n1. 打开 `设置`\n2. 找到 *Wi‑Fi*\n\n```kotlin\nval ok = true\n```\n> 完成后告诉你"
                    events.emit(KbotEvent.ToolStarted(sessionId, "t", "open_app", "打开应用 com.android.settings"))
                    delay(800)
                    events.emit(KbotEvent.ToolFinished(sessionId, "t", "open_app", true, "已打开"))
                    reply.chunked(6).forEach { events.emit(KbotEvent.TextDelta(sessionId, it)); delay(120) }
                    val m = ChatMessage.assistant(reply)
                    messages.append(sessionId, m)
                    events.emit(KbotEvent.MessageAppended(sessionId, m))
                    setState(sessionId, SessionState.COMPLETED)
                }
                return true
            }
            override fun stop(sessionId: String) { runBlocking { setState(sessionId, SessionState.IDLE) } }
            override fun resolveConfirmation(requestId: String, decision: ConfirmationDecision) {
                runBlocking {
                    val s = sessions.all.value.first { it.state == SessionState.AWAITING_CONFIRMATION }
                    events.emit(KbotEvent.ConfirmationResolved(s.id, requestId, decision == ConfirmationDecision.APPROVED))
                    setState(s.id, if (decision == ConfirmationDecision.APPROVED) SessionState.RUNNING else SessionState.IDLE)
                }
            }
            override fun displayOf(sessionId: String) = displays[sessionId]
            suspend fun setState(id: String, to: SessionState) {
                val from = sessions.get(id)!!.state
                sessions.setState(id, to)
                events.emit(KbotEvent.StateChanged(id, from, to))
            }
        }

        runBlocking {
            val done = sessions.create("b1", "整理相册")
            messages.append(done.id, ChatMessage.user("把相册里的截图整理一下"))
            messages.append(done.id, ChatMessage(Role.ASSISTANT, listOf(
                ContentBlock.Text("我先看看相册。"),
                ContentBlock.ToolUse("t1", "open_app", buildJsonObject { put("package_name", "com.android.gallery") }),
                ContentBlock.ToolUse("t2", "tap", buildJsonObject { put("node_id", "12") }),
            )))
            messages.append(done.id, ChatMessage(Role.USER, listOf(
                ContentBlock.ToolResult("t1", listOf(ContentBlock.Text("已打开")), false),
                ContentBlock.ToolResult("t2", listOf(ContentBlock.Text("点不到")), true),
            )))
            messages.append(done.id, ChatMessage.assistant("整理好了，共 **12** 张截图已移到「截图」相册。\n\n- 微信 5 张\n- 浏览器 7 张"))
            sessions.setState(done.id, SessionState.COMPLETED)
            sessions.setPinned(done.id, true)

            val run = sessions.create("b1", "查快递", DisplayMode.VIRTUAL)
            sessions.setState(run.id, SessionState.RUNNING)
            runtime.displays[run.id] = DisplayTarget.Virtual(7)
            val wait = sessions.create("b2", "订外卖")
            sessions.setState(wait.id, SessionState.AWAITING_CONFIRMATION)
            sessions.create("b2", "旧事").also { sessions.setArchived(it.id, true) }
            arbiter.acquire(DisplayTarget.Main, wait.id)

            val controller = RemoteController(
                scope, bots, sessions, messages, events, arbiter, screens, { runtime },
                FakePlatform(InetAddress.getByName("127.0.0.1")), InMemoryClientStore(),
                AssetSource { p -> File(web, p.removePrefix("web/")).takeIf { it.isFile }?.readBytes() },
                { s, _ -> s }, preferredPort = 8765,
            )
            controller.load()
            controller.startServing()
            val serving = controller.state.first { it is RemoteState.Serving } as RemoteState.Serving
            // 服务起来后再发事件，让看板的进度和确认条目出现
            delay(300)
            events.emit(KbotEvent.StateChanged(run.id, SessionState.IDLE, SessionState.RUNNING))
            events.emit(KbotEvent.Progress(run.id, 4, 20, "点击 #12"))
            events.emit(KbotEvent.StateChanged(wait.id, SessionState.IDLE, SessionState.RUNNING))
            events.emit(KbotEvent.StateChanged(wait.id, SessionState.RUNNING, SessionState.AWAITING_CONFIRMATION))
            events.emit(KbotEvent.ConfirmationRequested(ConfirmationRequest("c1", wait.id, SensitiveKind.PAYMENT, "要在外卖 App 里支付 ¥38.5")))

            val info = File("build/dev-harness.info")
            while (flag.exists()) {
                val st = controller.state.value
                if (st is RemoteState.Serving) info.writeText("${st.url}\n${st.pairingCode}\n")
                delay(500)
            }
            controller.stopServing()
        }
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    /** 不用图形库，手写一张纯色加几个色块的 PNG，当作虚拟屏画面。 */
    private fun fakePhoneScreen(): ByteArray {
        val w = 270; val h = 600
        val raw = ByteArrayOutputStream()
        for (y in 0 until h) {
            raw.write(0)
            for (x in 0 until w) {
                val card = x in 20..250 && (y in 60..150 || y in 170..260)
                val rgb = if (card) intArrayOf(255, 255, 255) else intArrayOf(0x2B, 0x6C, 0xB0)
                raw.write(rgb[0]); raw.write(rgb[1]); raw.write(rgb[2])
            }
        }
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        fun chunk(type: String, data: ByteArray) {
            val len = data.size
            out.write(byteArrayOf((len shr 24).toByte(), (len shr 16).toByte(), (len shr 8).toByte(), len.toByte()))
            val body = type.toByteArray() + data
            out.write(body)
            val crc = java.util.zip.CRC32().apply { update(body) }.value.toInt()
            out.write(byteArrayOf((crc shr 24).toByte(), (crc shr 16).toByte(), (crc shr 8).toByte(), crc.toByte()))
        }
        chunk("IHDR", byteArrayOf(0, 0, (w shr 8).toByte(), w.toByte(), 0, 0, (h shr 8).toByte(), h.toByte(), 8, 2, 0, 0, 0))
        val deflater = java.util.zip.Deflater()
        deflater.setInput(raw.toByteArray()); deflater.finish()
        val z = ByteArrayOutputStream(); val buf = ByteArray(4096)
        while (!deflater.finished()) z.write(buf, 0, deflater.deflate(buf))
        chunk("IDAT", z.toByteArray())
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }
}
