package com.konglong.kbot.remote

import com.konglong.kbot.core.confirm.ConfirmationDecision
import com.konglong.kbot.core.confirm.ConfirmationRequest
import com.konglong.kbot.core.confirm.SensitiveKind
import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.model.Role
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.FifoDisplayArbiter
import com.konglong.kbot.core.session.DisplayMode
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.remote.api.AssetSource
import com.konglong.kbot.remote.api.BotDto
import com.konglong.kbot.remote.api.DashboardDto
import com.konglong.kbot.remote.api.ErrorBody
import com.konglong.kbot.remote.api.LiveState
import com.konglong.kbot.remote.api.MessagesResponse
import com.konglong.kbot.remote.api.PairResponse
import com.konglong.kbot.remote.api.ProtocolJson
import com.konglong.kbot.remote.api.RemoteApi
import com.konglong.kbot.remote.api.ScreenshotService
import com.konglong.kbot.remote.api.SessionDto
import com.konglong.kbot.remote.auth.RemoteAuth
import com.konglong.kbot.remote.net.HttpResponse
import com.konglong.kbot.remote.net.HttpRequest
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RemoteApiTest {
    private val bots = FakeBots(bot("b1", "小助"), bot("b2", "管家"))
    private val sessions = FakeSessions()
    private val messages = FakeMessages()
    private val runtime = FakeRuntime()
    private val screens = FakeScreens()
    private val arbiter = FifoDisplayArbiter()
    private val live = LiveState()
    private var now = 10_000L
    private val auth = RemoteAuth(InMemoryClientStore(), { now })
    private val screenshots = ScreenshotService(screens, { runtime }, clock = { now }, minIntervalMillis = 1500)
    private val files = mutableMapOf("web/index.html" to "<html>hi</html>".toByteArray(), "web/app.js" to "x".toByteArray())
    private val api = RemoteApi(bots, sessions, messages, arbiter, { runtime }, auth, live, screenshots, AssetSource { files[it] }, { now })
    private lateinit var token: String

    @BeforeTest fun pair() {
        val r = api.pairForTest()
        token = r
    }

    private fun RemoteApi.pairForTest(): String {
        val resp = kotlinx.coroutines.runBlocking { handle(req("POST", "/api/pair", body = """{"code":"${auth.pairingCode.value}","name":"测试电脑"}""", token = null), "ip") }
        assertEquals(200, resp.status)
        return ProtocolJson.decodeFromString<PairResponse>(resp.text()).token
    }

    private fun req(method: String, path: String, query: Map<String, String> = emptyMap(), body: String = "", token: String? = this.tokenOrNull()): HttpRequest =
        HttpRequest(
            method, path, query,
            buildMap { if (token != null) put("authorization", "Bearer $token") },
            body.toByteArray(Charsets.UTF_8), keepAlive = true,
        )

    private fun tokenOrNull(): String? = if (this::token.isInitialized) token else null
    private fun HttpResponse.text() = body.toString(Charsets.UTF_8)
    private suspend fun call(method: String, path: String, query: Map<String, String> = emptyMap(), body: String = "") =
        api.handle(req(method, path, query, body), "ip")
    private inline fun <reified T> HttpResponse.json(): T = ProtocolJson.decodeFromString(text())

    // ---- 鉴权 ----

    @Test fun `除配对和网页外所有接口都要令牌`() = runTest {
        val paths = listOf(
            "GET" to "/api/me", "GET" to "/api/bots", "GET" to "/api/sessions", "POST" to "/api/sessions",
            "GET" to "/api/sessions/s1", "GET" to "/api/sessions/s1/messages", "POST" to "/api/sessions/s1/send",
            "POST" to "/api/sessions/s1/stop", "GET" to "/api/sessions/s1/screen", "GET" to "/api/confirmations",
            "POST" to "/api/confirmations/x", "GET" to "/api/dashboard", "GET" to "/api/不存在",
        )
        for ((m, p) in paths) {
            assertEquals(401, api.handle(req(m, p, token = null), "ip").status, "$m $p")
            assertEquals(401, api.handle(req(m, p, token = "bad"), "ip").status, "$m $p 错令牌")
        }
    }

    @Test fun `配对 错码 限流`() = runTest {
        val wrong = api.handle(req("POST", "/api/pair", body = """{"code":"1x","name":"a"}""", token = null), "9.9.9.9")
        assertEquals(401, wrong.status)
        assertEquals("wrong_code", wrong.json<ErrorBody>().error)
        repeat(3) { api.handle(req("POST", "/api/pair", body = """{"code":"1x"}""", token = null), "9.9.9.9") }
        val locked = api.handle(req("POST", "/api/pair", body = """{"code":"1x"}""", token = null), "9.9.9.9")
        assertEquals(429, locked.status)
        assertEquals("60", locked.headers["Retry-After"])
        assertEquals(60, locked.json<ErrorBody>().retryAfterSeconds)
    }

    @Test fun `配对只收 POST 和合法 JSON`() = runTest {
        assertEquals(405, api.handle(req("GET", "/api/pair", token = null), "ip").status)
        assertEquals(400, api.handle(req("POST", "/api/pair", body = "不是json", token = null), "ip").status)
        assertEquals(400, api.handle(req("POST", "/api/pair", body = "", token = null), "ip").status)
    }

    @Test fun `令牌有效`() = runTest {
        assertEquals(200, call("GET", "/api/me").status)
    }

    // ---- bot / session ----

    @Test fun `bot 列表带头像`() = runTest {
        val list = call("GET", "/api/bots").json<List<BotDto>>()
        assertEquals(listOf("小助", "管家"), list.map { it.name })
        assertEquals("🤖", list[0].avatarEmoji)
        assertEquals("#90CAF9", list[0].avatarColor)
    }

    @Test fun `新建 session`() = runTest {
        val s = call("POST", "/api/sessions", body = """{"botId":"b1"}""").json<SessionDto>()
        assertEquals("新对话", s.title)
        assertEquals("小助", s.botName)
        assertEquals("MAIN", s.displayMode)
        val v = call("POST", "/api/sessions", body = """{"botId":"b2","title":" 查快递 ","displayMode":"virtual"}""").json<SessionDto>()
        assertEquals("查快递", v.title)
        assertEquals("VIRTUAL", v.displayMode)
        assertEquals(DisplayMode.VIRTUAL, sessions.get(v.id)!!.displayMode)
    }

    @Test fun `新建 session 的错误`() = runTest {
        assertEquals(404, call("POST", "/api/sessions", body = """{"botId":"没有"}""").status)
        assertEquals(400, call("POST", "/api/sessions", body = """{}""").status)
        assertEquals(400, call("POST", "/api/sessions", body = """{"botId":"b1","displayMode":"X"}""").status)
        assertEquals(405, call("DELETE", "/api/sessions").status)
    }

    @Test fun `session 列表 置顶 归档 状态 搜索 过滤`() = runTest {
        val a = sessions.create("b1", "甲"); val b = sessions.create("b1", "乙"); val c = sessions.create("b2", "丙")
        sessions.setPinned(b.id, true)
        sessions.setArchived(c.id, true)
        sessions.setState(a.id, SessionState.RUNNING)
        fun ids(q: Map<String, String>) = kotlinx.coroutines.runBlocking { call("GET", "/api/sessions", q).json<List<SessionDto>>().map { it.title } }
        assertEquals(listOf("乙", "甲"), ids(emptyMap()), "默认不含归档，置顶在前")
        assertEquals(listOf("丙"), ids(mapOf("archived" to "only")))
        assertEquals(3, ids(mapOf("archived" to "include")).size)
        assertEquals(listOf("甲"), ids(mapOf("state" to "running")))
        assertEquals(listOf("丙"), ids(mapOf("botId" to "b2", "archived" to "include")))
        assertEquals(listOf("乙"), ids(mapOf("q" to "乙")))
        assertEquals(400, call("GET", "/api/sessions", mapOf("archived" to "x")).status)
        assertEquals(400, call("GET", "/api/sessions", mapOf("state" to "x")).status)
        val first = call("GET", "/api/sessions").json<List<SessionDto>>().first()
        assertTrue(first.pinned)
        assertEquals("小助", first.botName)
    }

    @Test fun `单个 session`() = runTest {
        val s = sessions.create("b1", "甲")
        assertEquals("甲", call("GET", "/api/sessions/${s.id}").json<SessionDto>().title)
        assertEquals(404, call("GET", "/api/sessions/没有").status)
    }

    // ---- 消息 ----

    @Test fun `消息列表 工具步骤和结果 图片占位 from 增量`() = runTest {
        val s = sessions.create("b1", "甲")
        messages.append(s.id, ChatMessage.user("打开设置"))
        messages.append(s.id, ChatMessage(Role.ASSISTANT, listOf(
            ContentBlock.Text("好的"),
            ContentBlock.ToolUse("t1", "open_app", buildJsonObject { put("package_name", "com.android.settings") }),
        )))
        messages.append(s.id, ChatMessage(Role.USER, listOf(
            ContentBlock.ToolResult("t1", listOf(ContentBlock.Text("已打开"), ContentBlock.Image("image/png", "AAAA")), isError = false),
            ContentBlock.Image("image/png", "BBBB"),
        )))
        val all = call("GET", "/api/sessions/${s.id}/messages").json<MessagesResponse>()
        assertEquals(3, all.total)
        assertEquals(listOf("user", "assistant", "user"), all.messages.map { it.role })
        val tool = all.messages[1].blocks[1]
        assertEquals("tool_use", tool.type)
        assertEquals("打开应用 com.android.settings", tool.text)
        val result = all.messages[2].blocks[0]
        assertEquals("tool_result", result.type)
        assertEquals("已打开\n[图片]", result.text)
        assertEquals(true, result.ok)
        val img = all.messages[2].blocks[1]
        assertEquals("image", img.type)
        assertNull(img.text)
        assertFalse(call("GET", "/api/sessions/${s.id}/messages").text().contains("BBBB"), "图片数据不外发")

        val inc = call("GET", "/api/sessions/${s.id}/messages", mapOf("from" to "2")).json<MessagesResponse>()
        assertEquals(listOf(2), inc.messages.map { it.index })
        assertEquals(0, call("GET", "/api/sessions/${s.id}/messages", mapOf("from" to "99")).json<MessagesResponse>().messages.size)
    }

    // ---- 发送 / 停止 ----

    @Test fun `发消息`() = runTest {
        val s = sessions.create("b1", "甲")
        assertEquals(200, call("POST", "/api/sessions/${s.id}/send", body = """{"text":" 你好 "}""").status)
        assertEquals(listOf(s.id to "你好"), runtime.sent)
    }

    @Test fun `发消息的各种失败`() = runTest {
        val s = sessions.create("b1", "甲")
        assertEquals(400, call("POST", "/api/sessions/${s.id}/send", body = """{"text":"  "}""").status)
        assertEquals(400, call("POST", "/api/sessions/${s.id}/send", body = """{"text":"${"a".repeat(20_001)}"}""").status)
        assertEquals(404, call("POST", "/api/sessions/没有/send", body = """{"text":"x"}""").status)
        assertEquals(405, call("GET", "/api/sessions/${s.id}/send").status)
        runtime.accept = false
        val busy = call("POST", "/api/sessions/${s.id}/send", body = """{"text":"x"}""")
        assertEquals(409, busy.status)
        assertEquals("busy", busy.json<ErrorBody>().error)
    }

    @Test fun `停止`() = runTest {
        val s = sessions.create("b1", "甲")
        assertEquals(200, call("POST", "/api/sessions/${s.id}/stop").status)
        assertEquals(listOf(s.id), runtime.stopped)
        assertEquals(404, call("POST", "/api/sessions/没有/stop").status)
    }

    // ---- 确认 ----

    private fun requestConfirm(session: String, id: String = "c1") {
        sessions.all.value = sessions.all.value.map { if (it.id == session) it.copy(state = SessionState.AWAITING_CONFIRMATION) else it }
        live.onEvent(KbotEvent.StateChanged(session, SessionState.IDLE, SessionState.RUNNING))
        live.onEvent(KbotEvent.StateChanged(session, SessionState.RUNNING, SessionState.AWAITING_CONFIRMATION))
        live.onEvent(KbotEvent.ConfirmationRequested(ConfirmationRequest(id, session, SensitiveKind.PAYMENT, "要付款 10 元")))
    }

    @Test fun `遥控接口不能同意敏感操作 只能拒绝`() = runTest {
        val s = sessions.create("b1", "甲")
        requestConfirm(s.id)
        assertTrue(call("GET", "/api/confirmations").text().contains("要付款 10 元"))
        val r = call("POST", "/api/confirmations/c1", body = """{"approve":true}""")
        assertEquals(403, r.status)
        assertTrue("approve_on_phone" in r.text())
        assertTrue(runtime.resolved.isEmpty(), "被拒绝的批准请求不能转给运行时")
        assertEquals(200, call("POST", "/api/confirmations/c1", body = """{"approve":false}""").status)
        assertEquals(listOf("c1" to ConfirmationDecision.DENIED), runtime.resolved)
    }

    @Test fun `不存在或已处理的确认不转发给运行时`() = runTest {
        assertEquals(404, call("POST", "/api/confirmations/乱写的", body = """{"approve":true}""").status)
        val s = sessions.create("b1", "甲")
        requestConfirm(s.id)
        live.onEvent(KbotEvent.ConfirmationResolved(s.id, "c1", true))
        assertEquals(404, call("POST", "/api/confirmations/c1", body = """{"approve":true}""").status)
        assertTrue(runtime.resolved.isEmpty())
    }

    // ---- 看板 ----

    @Test fun `看板 进度 屏幕 排队`() = runTest {
        val a = sessions.create("b1", "甲", DisplayMode.VIRTUAL)
        val b = sessions.create("b1", "乙")
        val c = sessions.create("b2", "丙")
        val d = sessions.create("b2", "丁")
        sessions.setState(a.id, SessionState.RUNNING)
        sessions.setState(b.id, SessionState.RUNNING)
        sessions.setState(c.id, SessionState.RUNNING)
        sessions.setState(d.id, SessionState.COMPLETED)
        runtime.displays[a.id] = DisplayTarget.Virtual(7)
        live.onEvent(KbotEvent.StateChanged(a.id, SessionState.IDLE, SessionState.RUNNING))
        live.onEvent(KbotEvent.Progress(a.id, 3, 20, "点击 #5"))
        // 乙占着主屏，丙在排队
        arbiter.acquire(DisplayTarget.Main, b.id)
        val waiter = launch { arbiter.acquire(DisplayTarget.Main, c.id) }
        yield()

        val dash = call("GET", "/api/dashboard").json<DashboardDto>()
        assertEquals(3, dash.running.size)
        val ta = dash.running.first { it.session.id == a.id }
        assertEquals(3, ta.step); assertEquals(20, ta.maxSteps); assertEquals("点击 #5", ta.note)
        assertEquals("virtual:7", ta.display); assertTrue(ta.hasScreen)
        val tb = dash.running.first { it.session.id == b.id }
        assertEquals("main", tb.display, "占着主屏的任务也要标出在哪块屏")
        val tc = dash.running.first { it.session.id == c.id }
        assertEquals(1, tc.queuePosition); assertEquals("main", tc.display); assertFalse(tc.hasScreen)
        assertEquals(listOf("丁"), dash.recent.map { it.title })
        val main = dash.displays.single { it.target == "main" }
        assertEquals("乙", main.holderTitle)
        assertEquals(listOf("丙"), main.queue.map { it.title })
        assertEquals(now, dash.serverTimeMillis)
        waiter.cancel()
    }

    @Test fun `看板 等确认的任务带确认信息`() = runTest {
        val s = sessions.create("b1", "甲")
        requestConfirm(s.id)
        val t = call("GET", "/api/dashboard").json<DashboardDto>().running.single()
        assertEquals("c1", t.confirmation?.requestId)
        assertEquals("PAYMENT", t.confirmation?.kind)
    }

    // ---- 虚拟屏截图 ----

    @Test fun `虚拟屏截图 和节流`() = runTest {
        val s = sessions.create("b1", "甲", DisplayMode.VIRTUAL)
        runtime.displays[s.id] = DisplayTarget.Virtual(3)
        val r1 = call("GET", "/api/sessions/${s.id}/screen", mapOf("w" to "300"))
        assertEquals(200, r1.status)
        assertEquals("image/png", r1.contentType)
        assertContentEquals(byteArrayOf(1, 2, 3), r1.body)
        assertEquals("false", r1.headers["X-Cached"])
        now += 500
        assertEquals("true", call("GET", "/api/sessions/${s.id}/screen", mapOf("w" to "300")).headers["X-Cached"])
        assertEquals(1, screens.captures, "节流窗口内不重复截屏")
        now += 1500
        assertEquals("false", call("GET", "/api/sessions/${s.id}/screen", mapOf("w" to "300")).headers["X-Cached"])
        assertEquals(2, screens.captures)
    }

    @Test fun `主屏和没占屏的 session 不给画面`() = runTest {
        val s = sessions.create("b1", "甲")
        assertEquals(404, call("GET", "/api/sessions/${s.id}/screen").status)
        runtime.displays[s.id] = DisplayTarget.Main
        val r = call("GET", "/api/sessions/${s.id}/screen")
        assertEquals(403, r.status)
        assertEquals(0, screens.captures)
    }

    @Test fun `截不到屏返回 503`() = runTest {
        val s = sessions.create("b1", "甲")
        runtime.displays[s.id] = DisplayTarget.Virtual(1)
        screens.bytes = null
        assertEquals(503, call("GET", "/api/sessions/${s.id}/screen").status)
    }

    @Test fun `两个网页同时要同一块屏 只截一次`() = runTest {
        val s = sessions.create("b1", "甲")
        runtime.displays[s.id] = DisplayTarget.Virtual(1)
        val rs = listOf(1, 2, 3).map { async { call("GET", "/api/sessions/${s.id}/screen") } }.map { it.await() }
        assertTrue(rs.all { it.status == 200 })
        assertEquals(1, screens.captures)
    }

    // ---- 静态网页 ----

    @Test fun `网页 无需令牌 带安全头`() = runTest {
        val r = api.handle(req("GET", "/", token = null), "ip")
        assertEquals(200, r.status)
        assertEquals("text/html; charset=utf-8", r.contentType)
        assertTrue(r.headers["Content-Security-Policy"]!!.contains("default-src 'none'"))
        assertEquals("text/javascript; charset=utf-8", api.handle(req("GET", "/app.js", token = null), "ip").contentType)
    }

    @Test fun `网页路径不能越界`() = runTest {
        for (p in listOf("/../secret", "/a/../index.html", "/./index.html", "/nope.html", "//etc/passwd", "/a b", "/.hidden/x")) {
            assertEquals(404, api.handle(req("GET", p, token = null), "ip").status, p)
        }
        assertEquals(405, api.handle(req("POST", "/", token = null), "ip").status)
    }

    @Test fun `错误信息不泄露内部异常`() = runTest {
        val boom = RemoteApi(bots, sessions, object : com.konglong.kbot.core.repo.MessageRepository by messages {
            override suspend fun list(sessionId: String): List<ChatMessage> = throw IllegalStateException("秘密路径 /data/x")
        }, arbiter, { runtime }, auth, live, screenshots, AssetSource { null }, { now })
        val s = sessions.create("b1", "甲")
        val r = boom.handle(req("GET", "/api/sessions/${s.id}/messages"), "ip")
        assertEquals(500, r.status)
        assertFalse(r.text().contains("秘密"))
    }

    @Test fun `加密的推理内容不发到网页上`() {
        val thought = ContentBlock.Reasoning(com.konglong.kbot.core.model.ProviderKind.OPENAI,
            kotlinx.serialization.json.JsonObject(mapOf("encrypted_content" to kotlinx.serialization.json.JsonPrimitive("密文"))))
        val sent = com.konglong.kbot.remote.api.Mapping.message(0, ChatMessage(Role.ASSISTANT, listOf(thought, ContentBlock.Text("好"))))
        assertEquals(listOf("text"), sent.blocks.map { it.type })
    }
}
