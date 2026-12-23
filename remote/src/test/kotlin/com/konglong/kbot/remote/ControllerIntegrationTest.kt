package com.konglong.kbot.remote

import com.konglong.kbot.core.confirm.ConfirmationRequest
import com.konglong.kbot.core.confirm.SensitiveKind
import com.konglong.kbot.core.event.EventBus
import com.konglong.kbot.core.event.FlowEventBus
import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.screen.FifoDisplayArbiter
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.remote.api.AssetSource
import com.konglong.kbot.remote.api.PairResponse
import com.konglong.kbot.remote.api.ProtocolJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.net.InetAddress
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FakePlatform(var address: InetAddress? = InetAddress.getByName("127.0.0.1")) : RemotePlatform {
    var onChanged: (() -> Unit)? = null
    var keepAlive: String? = null
    var keepAliveStops = 0
    /** 模拟系统注册网络监听比较慢。 */
    var watchDelayMillis = 0L
    override fun lanAddress() = address
    override fun watchNetwork(onChanged: () -> Unit): AutoCloseable {
        if (watchDelayMillis > 0) Thread.sleep(watchDelayMillis)
        this.onChanged = onChanged
        return AutoCloseable { this.onChanged = null }
    }
    override fun startKeepAlive(url: String) { keepAlive = url }
    override fun stopKeepAlive() { keepAlive = null; keepAliveStops++ }
    override val debuggable = false
}

/** 在 JVM 上起真的服务，用 OkHttp 连本机端口。不连设备、不用模拟器。 */
class ControllerIntegrationTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val bots = FakeBots(bot("b1", "小助"))
    private val sessions = FakeSessions()
    private val runtime = FakeRuntime()
    private val events: EventBus = FlowEventBus()
    private val platform = FakePlatform()
    private val store = InMemoryClientStore()
    private val http = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build()
    private lateinit var controller: RemoteController
    private lateinit var base: String

    @BeforeTest fun setUp() {
        controller = RemoteController(
            scope, bots, sessions, FakeMessages(), events, FifoDisplayArbiter(), FakeScreens(), { runtime },
            platform, store, AssetSource { if (it == "web/index.html") "<html>遥控</html>".toByteArray() else null },
            { s, _ -> s }, preferredPort = 0,
        )
        controller.load()
    }

    @AfterTest fun tearDown() {
        controller.stopServing()
        scope.cancel()
    }

    private fun startAndWait(): RemoteState.Serving {
        controller.startServing()
        val s = runBlocking { withTimeout(5000) { controller.state.first { it !is RemoteState.Off } } }
        val serving = s as? RemoteState.Serving ?: error("没起来：$s")
        base = serving.url.trimEnd('/')
        return serving
    }

    private fun get(path: String, token: String? = null): Response =
        http.newCall(Request.Builder().url(base + path).apply { token?.let { header("Authorization", "Bearer $it") } }.build()).execute()

    private fun post(path: String, json: String, token: String? = null): Response =
        http.newCall(Request.Builder().url(base + path).post(json.toRequestBody("application/json".toMediaType()))
            .apply { token?.let { header("Authorization", "Bearer $it") } }.build()).execute()

    private fun pair(code: String): Response = post("/api/pair", """{"code":"$code","name":"测试"}""")

    private fun pairOk(): String {
        val code = (controller.state.value as RemoteState.Serving).pairingCode
        return pair(code).use { ProtocolJson.decodeFromString<PairResponse>(it.body!!.string()).token }
    }

    private class WsClient(val ws: WebSocket, val inbox: LinkedBlockingQueue<String>, val closed: LinkedBlockingQueue<Int>) {
        fun next(timeoutMs: Long = 3000): String? = inbox.poll(timeoutMs, TimeUnit.MILLISECONDS)
        fun nextOfType(type: String, timeoutMs: Long = 3000): kotlinx.serialization.json.JsonObject? {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val m = next(200) ?: continue
                val o = Json.parseToJsonElement(m).jsonObject
                if (o["type"]?.jsonPrimitive?.content == type) return o
            }
            return null
        }
        fun closeCode(timeoutMs: Long = 3000): Int? = closed.poll(timeoutMs, TimeUnit.MILLISECONDS)
    }

    private fun connectWs(token: String?, origin: String? = null): WsClient {
        val inbox = LinkedBlockingQueue<String>()
        val closed = LinkedBlockingQueue<Int>()
        val req = Request.Builder().url(base.replace("http://", "ws://") + "/ws").apply { origin?.let { header("Origin", it) } }.build()
        val ws = http.newWebSocket(req, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) { inbox.add(text) }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { closed.add(code); webSocket.close(code, null) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { closed.add(code) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { closed.add(-1) }
        })
        if (token != null) ws.send("""{"type":"auth","token":"$token"}""")
        return WsClient(ws, inbox, closed)
    }

    // ---- 开关和状态 ----

    @Test fun `默认关闭`() {
        assertEquals(RemoteState.Off, controller.state.value)
    }

    @Test fun `打开后给出地址和配对码 通知保活 关闭后端口不再响应`() {
        val s = startAndWait()
        assertTrue(Regex("http://127\\.0\\.0\\.1:\\d+/").matches(s.url))
        assertTrue(Regex("\\d{6}").matches(s.pairingCode))
        assertEquals(0, s.connectedClients)
        assertEquals(s.url, platform.keepAlive)
        get("/").use { assertEquals(200, it.code) }

        controller.stopServing()
        assertEquals(RemoteState.Off, controller.state.value)
        assertNull(platform.keepAlive)
        val failed = runCatching { get("/").close() }.isFailure
        assertTrue(failed, "关闭后连接应被拒绝")
    }

    @Test fun `没连 Wi-Fi 打不开 给出原因`() {
        platform.address = null
        controller.startServing()
        val s = runBlocking { withTimeout(5000) { controller.state.first { it !is RemoteState.Off } } }
        assertTrue(s is RemoteState.Error && "Wi‑Fi" in s.message)
        assertNull(platform.keepAlive)
    }

    @Test fun `离开 Wi-Fi 自动停止并关掉保活`() {
        startAndWait()
        platform.address = null
        platform.onChanged!!.invoke()
        assertTrue(controller.state.value is RemoteState.Error)
        assertNull(platform.keepAlive)
        assertTrue(runCatching { get("/").close() }.isFailure)
    }

    @Test fun `Wi-Fi 地址没变的回调不会停服务`() {
        startAndWait()
        platform.onChanged!!.invoke()
        assertTrue(controller.state.value is RemoteState.Serving)
    }

    @Test fun `显示已开启时 Wi-Fi 监听和保活都已就位`() {
        platform.watchDelayMillis = 300
        startAndWait()
        assertTrue(platform.onChanged != null, "Serving 发布时还没注册 Wi‑Fi 监听")
        assertTrue(platform.keepAlive != null, "Serving 发布时还没开保活")
    }

    @Test fun `还在启动时点了关闭，不会过一会又自己开起来`() {
        platform.watchDelayMillis = 300
        controller.startServing()
        Thread.sleep(100)
        controller.stopServing()
        Thread.sleep(600)
        assertEquals(RemoteState.Off, controller.state.value)
        assertNull(platform.keepAlive)
        assertNull(platform.onChanged)
        startAndWait()
        assertTrue(platform.keepAlive != null)
    }

    @Test fun `重复打开不会起两个服务`() {
        val s = startAndWait()
        controller.startServing(); controller.startServing()
        Thread.sleep(200)
        assertEquals((controller.state.value as RemoteState.Serving).url, s.url)
    }

    @Test fun `关掉再打开能正常服务`() {
        repeat(10) {
            startAndWait()
            controller.stopServing()
            startAndWait()
            get("/").use { assertEquals(200, it.code) }
        }
    }

    // ---- HTTP ----

    @Test fun `配对流程和鉴权`() {
        startAndWait()
        get("/api/bots").use { assertEquals(401, it.code) }
        pair("000000").use { assertEquals(401, it.code) }
        val token = pairOk()
        get("/api/bots", token).use { assertEquals(200, it.code); assertTrue("小助" in it.body!!.string()) }
        get("/api/bots", token + "x").use { assertEquals(401, it.code) }
        assertEquals(1, controller.clients.value.size)
        // 配对码用掉就作废，状态里的码已经换了
        val newCode = (controller.state.value as RemoteState.Serving).pairingCode
        assertTrue(Regex("\\d{6}").matches(newCode))
    }

    @Test fun `输错多次被限流 返回 429`() {
        startAndWait()
        val codes = (1..6).map { pair("12345x").use { r -> r.code } }
        assertEquals(listOf(401, 401, 401, 401, 429, 429), codes)
    }

    @Test fun `HTTP 长连接上连续请求`() {
        startAndWait()
        val token = pairOk()
        repeat(5) { get("/api/bots", token).use { r -> assertEquals(200, r.code) } }
    }

    @Test fun `坏请求得到 400 而不是挂住`() {
        startAndWait()
        java.net.Socket("127.0.0.1", base.substringAfterLast(':').toInt()).use { s ->
            s.soTimeout = 3000
            s.getOutputStream().write("乱七八糟\r\n\r\n".toByteArray())
            val line = s.getInputStream().bufferedReader().readLine()
            assertTrue(line.startsWith("HTTP/1.1 400"), line)
        }
    }

    @Test fun `发消息走到运行时`() {
        startAndWait()
        val token = pairOk()
        val s = runBlocking { sessions.create("b1", "甲") }
        post("/api/sessions/${s.id}/send", """{"text":"你好"}""", token).use { assertEquals(200, it.code) }
        assertEquals(listOf(s.id to "你好"), runtime.sent)
    }

    // ---- WebSocket ----

    @Test fun `WebSocket 先认证 再收到推送`() {
        startAndWait()
        val token = pairOk()
        val c = connectWs(token)
        assertNotNull(c.nextOfType("ready"))
        runBlocking { withTimeout(3000) { controller.state.first { (it as? RemoteState.Serving)?.connectedClients == 1 } } }

        events.emit(KbotEvent.TextDelta("s1", "你好"))
        val delta = c.nextOfType("text_delta")!!
        assertEquals("s1", delta["sessionId"]!!.jsonPrimitive.content)
        assertEquals("你好", delta["text"]!!.jsonPrimitive.content)

        events.emit(KbotEvent.ConfirmationRequested(ConfirmationRequest("c1", "s1", SensitiveKind.SEND_MESSAGE, "发消息")))
        assertEquals("c1", c.nextOfType("confirmation")!!["requestId"]!!.jsonPrimitive.content)

        events.emit(KbotEvent.StateChanged("s1", SessionState.IDLE, SessionState.RUNNING))
        assertEquals("RUNNING", c.nextOfType("state")!!["to"]!!.jsonPrimitive.content)

        c.ws.send("""{"type":"ping"}""")
        assertNotNull(c.nextOfType("pong"))

        c.ws.close(1000, null)
        runBlocking { withTimeout(3000) { controller.state.first { (it as? RemoteState.Serving)?.connectedClients == 0 } } }
    }

    @Test fun `session 列表变化会提醒网页`() {
        startAndWait()
        val c = connectWs(pairOk())
        c.nextOfType("ready")
        runBlocking { sessions.create("b1", "新的") }
        assertNotNull(c.nextOfType("sessions_changed"))
        c.ws.close(1000, null)
    }

    @Test fun `令牌不对的 WebSocket 被关掉 收不到任何事件`() {
        startAndWait()
        val c = connectWs("错的令牌")
        assertEquals(1008, c.closeCode())
        assertNull(c.nextOfType("ready", 200))
    }

    @Test fun `没带令牌直接发别的消息也被关`() {
        startAndWait()
        val c = connectWs(null)
        c.ws.send("""{"type":"ping"}""")
        assertEquals(1008, c.closeCode())
    }

    private fun getWithHost(host: String, path: String = "/"): Int =
        http.newCall(Request.Builder().url(base + path).header("Host", host).build()).execute().use { it.code }

    @Test fun `伪造 Host 的请求一律 403`() {
        val s = startAndWait()
        val port = s.url.trimEnd('/').substringAfterLast(':').trimEnd('/')
        assertEquals(403, getWithHost("evil.example:$port"))
        assertEquals(403, getWithHost("evil.example"))
        assertEquals(403, getWithHost("127.0.0.1:1"), "端口不对也不行")
        assertEquals(403, getWithHost("localhost:$port"), "正式包不认 localhost")
        assertEquals(403, getWithHost("evil.example:$port", "/api/bots"))
        assertEquals(200, getWithHost("127.0.0.1:$port"))
    }

    @Test fun `WebSocket 的 Host 和 Origin 都要是允许的地址`() {
        val s = startAndWait()
        val token = pairOk()
        val port = s.url.trimEnd('/').substringAfterLast(':')
        // Host 和 Origin 互相一致，但都是别的域名
        val inbox = LinkedBlockingQueue<String>()
        val closed = LinkedBlockingQueue<Int>()
        val req = Request.Builder().url(base.replace("http://", "ws://") + "/ws")
            .header("Host", "evil.example:$port").header("Origin", "http://evil.example:$port").build()
        val ws = http.newWebSocket(req, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) { inbox.add(text) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { closed.add(response?.code ?: -1) }
        })
        ws.send("""{"type":"auth","token":"$token"}""")
        assertEquals(403, closed.poll(3, TimeUnit.SECONDS))
        assertNull(inbox.poll(200, TimeUnit.MILLISECONDS))
    }

    @Test fun `来源和 Host 不一致的网页连不上`() {
        startAndWait()
        val token = pairOk()
        val c = connectWs(token, origin = "http://evil.example")
        assertEquals(-1, c.closeCode(), "握手被 403 拒绝")
        val ok = connectWs(token, origin = base)
        assertNotNull(ok.nextOfType("ready"))
        ok.ws.close(1000, null)
    }

    @Test fun `吊销后在线连接立即断开 令牌作废`() {
        startAndWait()
        val token = pairOk()
        val c = connectWs(token)
        c.nextOfType("ready")
        controller.revoke(controller.clients.value.single().id)
        assertEquals(1008, c.closeCode())
        get("/api/bots", token).use { assertEquals(401, it.code) }
        assertTrue(controller.clients.value.isEmpty())
    }

    @Test fun `关闭服务时在线连接被断开`() {
        startAndWait()
        val c = connectWs(pairOk())
        c.nextOfType("ready")
        controller.stopServing()
        assertNotNull(c.closeCode())
    }

    @Test fun `令牌在重启服务后仍然有效`() {
        startAndWait()
        val token = pairOk()
        controller.stopServing()
        startAndWait()
        get("/api/bots", token).use { assertEquals(200, it.code) }
    }
}
