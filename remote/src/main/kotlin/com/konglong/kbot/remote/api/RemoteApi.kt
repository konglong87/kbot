package com.konglong.kbot.remote.api

import com.konglong.kbot.core.confirm.ConfirmationDecision
import com.konglong.kbot.core.repo.BotRepository
import com.konglong.kbot.core.repo.MessageRepository
import com.konglong.kbot.core.repo.SessionQuery
import com.konglong.kbot.core.repo.SessionRepository
import com.konglong.kbot.core.screen.DisplayArbiter
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.session.DisplayMode
import com.konglong.kbot.core.session.Session
import com.konglong.kbot.core.session.SessionRuntime
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.core.session.UserTurn
import com.konglong.kbot.core.session.isActive
import com.konglong.kbot.remote.auth.PairResult
import com.konglong.kbot.remote.auth.RemoteAuth
import com.konglong.kbot.remote.net.HttpRequest
import com.konglong.kbot.remote.net.HttpResponse
import kotlinx.coroutines.flow.first
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString

/** 网页文件的来源（手机上是 assets/web，测试里是内存）。 */
fun interface AssetSource {
    fun read(path: String): ByteArray?
}

/**
 * 全部 HTTP 接口，纯逻辑：只依赖 :core 的接口，不碰 Android 和 socket，能在电脑上直接测。
 * 除了 `POST /api/pair` 和静态网页，所有接口都要带 `Authorization: Bearer <令牌>`。
 */
class RemoteApi(
    private val bots: BotRepository,
    private val sessions: SessionRepository,
    private val messages: MessageRepository,
    private val arbiter: DisplayArbiter,
    private val runtime: () -> SessionRuntime,
    private val auth: RemoteAuth,
    private val live: LiveState,
    private val screenshots: ScreenshotService,
    private val assets: AssetSource,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** 按令牌认出是哪台电脑；没带或无效返回 null。 */
    fun authenticate(req: HttpRequest): String? = auth.authenticate(req.bearerToken)

    suspend fun handle(req: HttpRequest, peer: String): HttpResponse {
        return try {
            route(req, peer)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: BadRequest) {
            error(400, "bad_request", e.message ?: "请求不对")
        } catch (e: SerializationException) {
            error(400, "bad_request", "请求内容不是正确的 JSON")
        } catch (e: IllegalArgumentException) {
            error(400, "bad_request", "请求内容不对")
        } catch (e: Exception) {
            // 不把内部异常信息和堆栈发给网页
            error(500, "internal", "手机这边出错了")
        }
    }

    private class BadRequest(message: String) : Exception(message)

    private suspend fun route(req: HttpRequest, peer: String): HttpResponse {
        val path = req.path
        if (!path.startsWith("/api/")) return serveStatic(req)

        val seg = path.removePrefix("/api/").trimEnd('/').split('/')
        if (seg == listOf("pair")) {
            if (req.method != "POST") return methodNotAllowed("POST")
            return pair(req, peer)
        }
        auth.authenticate(req.bearerToken) ?: return error(401, "unauthorized", "还没有配对，或者配对已被取消")

        return when {
            seg == listOf("me") -> get(req) { json(MeResponse(auth.authenticate(req.bearerToken) ?: "")) }
            seg == listOf("bots") -> get(req) { listBots() }
            seg == listOf("dashboard") -> get(req) { dashboard() }
            seg == listOf("confirmations") -> get(req) {
                json(live.pendingConfirmations().map(Mapping::confirmation))
            }
            seg.size == 2 && seg[0] == "confirmations" -> post(req) { resolveConfirmation(seg[1], req) }
            seg == listOf("sessions") -> when (req.method) {
                "GET" -> listSessions(req)
                "POST" -> createSession(req)
                else -> methodNotAllowed("GET, POST")
            }
            seg.size == 2 && seg[0] == "sessions" -> get(req) { sessionOr404(seg[1]) { json(Mapping.session(it, botName(it.botId))) } }
            seg.size == 3 && seg[0] == "sessions" -> when (seg[2]) {
                "messages" -> get(req) { sessionOr404(seg[1]) { listMessages(it.id, req) } }
                "send" -> post(req) { sessionOr404(seg[1]) { send(it, req) } }
                "stop" -> post(req) { sessionOr404(seg[1]) { stop(it) } }
                "screen" -> get(req) { sessionOr404(seg[1]) { screen(it, req) } }
                else -> error(404, "not_found", "没有这个接口")
            }
            else -> error(404, "not_found", "没有这个接口")
        }
    }

    // ---- 配对 ----

    private fun pair(req: HttpRequest, peer: String): HttpResponse {
        val body = decode<PairRequest>(req)
        return when (val r = auth.pair(body.code, body.name, peer)) {
            is PairResult.Success -> json(PairResponse(r.clientId, r.token))
            is PairResult.WrongCode -> error(401, "wrong_code", "配对码不对或已过期，还能再试 ${r.remainingAttempts} 次")
            is PairResult.Locked -> HttpResponse(
                429,
                ProtocolJson.encodeToString(ErrorBody("locked", "输错次数太多，请 ${r.retryAfterSeconds} 秒后再试", r.retryAfterSeconds)).toByteArray(),
                JSON,
                mapOf("Retry-After" to r.retryAfterSeconds.toString()),
            )
            PairResult.Paused -> error(423, "pairing_paused", "配对失败次数太多，已暂停。请在手机上点「换一个」后再试")
            PairResult.TooManyClients -> error(409, "too_many_clients", "已配对的电脑太多了，请先在手机上移除不用的")
        }
    }

    // ---- bot / session ----

    private suspend fun listBots(): HttpResponse = json(bots.observeAll().first().map(Mapping::bot))

    private suspend fun botName(id: String): String? = bots.get(id)?.name

    private suspend fun listSessions(req: HttpRequest): HttpResponse {
        val archived = req.query["archived"] ?: "exclude"
        if (archived !in listOf("exclude", "include", "only")) throw BadRequest("archived 只能是 exclude、include 或 only")
        val state = req.query["state"]?.takeIf { it.isNotEmpty() }?.let { s ->
            SessionState.entries.firstOrNull { it.name.equals(s, ignoreCase = true) } ?: throw BadRequest("不认识的状态：$s")
        }
        val query = SessionQuery(
            botId = req.query["botId"]?.takeIf { it.isNotEmpty() },
            includeArchived = archived != "exclude",
            search = req.query["q"].orEmpty().take(100),
        )
        val names = bots.observeAll().first().associate { it.id to it.name }
        val list = sessions.observe(query).first()
            .filter { archived != "only" || it.archived }
            .filter { state == null || it.state == state }
            .map { Mapping.session(it, names[it.botId]) }
        return json(list)
    }

    private suspend fun createSession(req: HttpRequest): HttpResponse {
        val body = decode<NewSessionRequest>(req)
        if (body.botId.isEmpty()) throw BadRequest("缺少 botId")
        val bot = bots.get(body.botId) ?: return error(404, "not_found", "没有这个 bot")
        val mode = when (body.displayMode?.uppercase()) {
            null, "", "MAIN" -> DisplayMode.MAIN
            "VIRTUAL" -> DisplayMode.VIRTUAL
            else -> throw BadRequest("displayMode 只能是 MAIN 或 VIRTUAL")
        }
        val title = body.title?.trim()?.take(60)?.takeIf { it.isNotEmpty() } ?: DEFAULT_TITLE
        val s = sessions.create(bot.id, title, mode)
        return json(Mapping.session(s, bot.name))
    }

    private suspend inline fun sessionOr404(id: String, block: (Session) -> HttpResponse): HttpResponse {
        val s = sessions.get(id) ?: return error(404, "not_found", "没有这个对话")
        return block(s)
    }

    private suspend fun listMessages(sessionId: String, req: HttpRequest): HttpResponse {
        val all = messages.list(sessionId)
        val from = (req.query["from"]?.toIntOrNull() ?: 0).coerceIn(0, all.size)
        return json(MessagesResponse(all.size, all.drop(from).mapIndexed { i, m -> Mapping.message(from + i, m) }))
    }

    private suspend fun send(session: Session, req: HttpRequest): HttpResponse {
        val text = decode<SendRequest>(req).text.trim()
        if (text.isEmpty()) throw BadRequest("消息不能是空的")
        if (text.length > MAX_TEXT) throw BadRequest("消息太长了")
        val accepted = runtime().send(session.id, UserTurn(text))
        return if (accepted) json(OkResponse()) else error(409, "busy", "这个对话正在运行，请先停止或等它结束")
    }

    private fun stop(session: Session): HttpResponse {
        runtime().stop(session.id)
        return json(OkResponse())
    }

    private suspend fun screen(session: Session, req: HttpRequest): HttpResponse {
        val w = req.query["w"]?.toIntOrNull() ?: 360
        return when (val r = screenshots.get(session.id, w)) {
            is ScreenResult.Image -> HttpResponse(200, r.bytes, r.mediaType, mapOf("X-Cached" to r.cached.toString()))
            is ScreenResult.Unavailable -> error(r.status, "screen_unavailable", r.message)
        }
    }

    // ---- 确认 ----

    private fun resolveConfirmation(requestId: String, req: HttpRequest): HttpResponse {
        val pending = live.pendingConfirmations().firstOrNull { it.id == requestId }
            ?: return error(404, "not_found", "这个确认已经处理过了，或者不存在")
        // 同意敏感操作只能在手机上做；遥控接口只能拒绝
        if (decode<ConfirmRequest>(req).approve) return error(403, "approve_on_phone", "请在手机上确认敏感操作")
        runtime().resolveConfirmation(pending.id, ConfirmationDecision.DENIED)
        return json(OkResponse())
    }

    // ---- 看板 ----

    private suspend fun dashboard(): HttpResponse {
        val names = bots.observeAll().first().associate { it.id to it.name }
        val all = sessions.observe(SessionQuery(includeArchived = false)).first()
        val titles = all.associate { it.id to it.title }
        val occupancy = arbiter.occupancy.value
        val rt = runtime()

        val running = all.filter { it.state.isActive }.sortedBy { it.updatedAtMillis }.map { s ->
            val p = live.of(s.id)
            val target = rt.displayOf(s.id)
            val held = occupancy.entries.firstOrNull { it.value.holder == s.id }?.key
            val queued = occupancy.entries.firstNotNullOfOrNull { (t, o) -> o.queue.indexOf(s.id).takeIf { it >= 0 }?.let { t to it + 1 } }
            TaskDto(
                session = Mapping.session(s, names[s.botId]),
                step = p?.step ?: 0,
                maxSteps = p?.maxSteps ?: 0,
                note = p?.note.orEmpty(),
                confirmation = p?.confirmation?.takeIf { s.state == SessionState.AWAITING_CONFIRMATION }?.let(Mapping::confirmation),
                display = (target ?: held ?: queued?.first)?.let(Mapping::targetKey),
                queuePosition = queued?.second,
                hasScreen = target is DisplayTarget.Virtual,
            )
        }
        val recent = all.filter { !it.state.isActive && (it.state == SessionState.COMPLETED || it.state == SessionState.FAILED) }
            .sortedByDescending { it.updatedAtMillis }.take(RECENT_COUNT).map { Mapping.session(it, names[it.botId]) }
        val displays = occupancy.map { (t, o) ->
            DisplayDto(
                Mapping.targetKey(t), o.holder, o.holder?.let { titles[it] },
                o.queue.map { QueuedDto(it, titles[it].orEmpty()) },
            )
        }.sortedBy { it.target }
        return json(DashboardDto(running, recent, displays, clock()))
    }

    // ---- 静态网页 ----

    private fun serveStatic(req: HttpRequest): HttpResponse {
        if (req.method != "GET" && req.method != "HEAD") return methodNotAllowed("GET, HEAD")
        val rel = if (req.path == "/") "index.html" else req.path.removePrefix("/")
        if (!SAFE_PATH.matches(rel) || rel.split('/').any { it == ".." || it == "." }) return error(404, "not_found", "找不到这个页面")
        val bytes = assets.read("web/$rel") ?: return error(404, "not_found", "找不到这个页面")
        val type = contentType(rel)
        val headers = if (type.startsWith("text/html")) mapOf("Content-Security-Policy" to CSP) else emptyMap()
        return HttpResponse(200, bytes, type, headers)
    }

    // ---- 小工具 ----

    private inline fun get(req: HttpRequest, block: () -> HttpResponse): HttpResponse =
        if (req.method == "GET") block() else methodNotAllowed("GET")

    private inline fun post(req: HttpRequest, block: () -> HttpResponse): HttpResponse =
        if (req.method == "POST") block() else methodNotAllowed("POST")

    private inline fun <reified T> decode(req: HttpRequest): T {
        if (req.body.isEmpty()) throw BadRequest("缺少请求内容")
        return ProtocolJson.decodeFromString(req.body.toString(Charsets.UTF_8))
    }

    private inline fun <reified T> json(value: T): HttpResponse =
        HttpResponse(200, ProtocolJson.encodeToString(value).toByteArray(Charsets.UTF_8), JSON)

    private fun error(status: Int, code: String, message: String): HttpResponse =
        HttpResponse(status, ProtocolJson.encodeToString(ErrorBody(code, message)).toByteArray(Charsets.UTF_8), JSON)

    private fun methodNotAllowed(allow: String) = HttpResponse(
        405,
        ProtocolJson.encodeToString(ErrorBody("method_not_allowed", "这个接口不支持这种请求方式")).toByteArray(Charsets.UTF_8),
        JSON,
        mapOf("Allow" to allow),
    )

    private fun contentType(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "html" -> "text/html; charset=utf-8"
        "js" -> "text/javascript; charset=utf-8"
        "css" -> "text/css; charset=utf-8"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "ico" -> "image/x-icon"
        "json" -> "application/json; charset=utf-8"
        else -> "application/octet-stream"
    }

    companion object {
        const val JSON = "application/json; charset=utf-8"
        const val DEFAULT_TITLE = "新对话"
        const val MAX_TEXT = 20_000
        const val RECENT_COUNT = 5
        private val SAFE_PATH = Regex("^[A-Za-z0-9._-]+(/[A-Za-z0-9._-]+)*$")

        /** 网页只允许加载自己的脚本和样式，不连外网。 */
        const val CSP = "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' blob: data:; " +
            "connect-src 'self' ws:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'"
    }
}
