package com.konglong.kbot.remote.server

import com.konglong.kbot.remote.api.ErrorBody
import com.konglong.kbot.remote.api.EventEncoder
import com.konglong.kbot.remote.api.ProtocolJson
import com.konglong.kbot.remote.api.RemoteApi
import com.konglong.kbot.remote.auth.RemoteAuth
import com.konglong.kbot.remote.net.HttpParseException
import com.konglong.kbot.remote.net.HttpParser
import com.konglong.kbot.remote.net.HttpRequest
import com.konglong.kbot.remote.net.HttpResponse
import com.konglong.kbot.remote.net.LanPolicy
import com.konglong.kbot.remote.net.WsCodec
import com.konglong.kbot.remote.net.WsMessageAssembler
import com.konglong.kbot.remote.net.WsProtocolException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

/**
 * 局域网里的 HTTP + WebSocket 服务。自己实现，不依赖第三方库；一条连接一个协程，阻塞读写放在 IO 线程。
 * 只绑定传进来的那个 Wi‑Fi 地址，并且每个连接都再核对一次来源地址是不是局域网。
 */
class LanServer(
    private val scope: CoroutineScope,
    private val api: RemoteApi,
    private val hub: WsHub,
    private val auth: RemoteAuth,
    /** 是否额外在 127.0.0.1 上监听（只给调试包用，方便 adb forward）。 */
    private val listenLoopback: Boolean = false,
    private val maxConnections: Int = 48,
    private val readTimeoutMillis: Int = 15_000,
    private val wsAuthTimeoutMillis: Int = 5_000,
    private val wsIdleTimeoutMillis: Int = 75_000,
    private val wsPingIntervalMillis: Long = 30_000,
) {
    private val sockets = LinkedHashSet<Socket>()
    private val listeners = mutableListOf<ServerSocket>()
    private val active = AtomicInteger(0)
    private var job: Job? = null

    /** 允许的 Host 头（小写）：只有服务实际监听的 `<地址>:<端口>`，调试包再加本机回环；防止别的域名指到手机上来。 */
    @Volatile private var allowedHosts: Set<String> = emptySet()

    /** 开始监听，返回实际端口。[preferredPort] 被占用就退而求其次用系统分配的随机端口。 */
    @Synchronized
    fun start(address: InetAddress, preferredPort: Int): Int {
        check(job == null) { "已经在运行" }
        val main = bind(address, preferredPort) ?: bind(address, 0) ?: throw IOException("无法监听端口")
        listeners += main
        val port = main.localPort
        val hosts = mutableSetOf("${hostLiteral(address)}:$port")
        if (listenLoopback) hosts += listOf("127.0.0.1:$port", "localhost:$port")
        allowedHosts = hosts
        if (listenLoopback && !address.isLoopbackAddress) {
            bind(InetAddress.getByName("127.0.0.1"), port)?.let { listeners += it }
        }
        val parent = Job(scope.coroutineContext[Job])
        job = parent
        for (l in listeners) {
            CoroutineScope(scope.coroutineContext + parent).launch(Dispatchers.IO) { acceptLoop(l) }
        }
        return port
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
        listeners.forEach { runCatching { it.close() } }
        listeners.clear()
        val open = synchronized(sockets) { sockets.toList() }
        open.forEach { runCatching { it.close() } }
        hub.closeAll()
    }

    private fun bind(address: InetAddress, port: Int): ServerSocket? = try {
        ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(address, port), 16)
        }
    } catch (e: IOException) {
        null
    }

    private suspend fun acceptLoop(listener: ServerSocket) {
        val loopbackListener = listener.inetAddress.isLoopbackAddress
        while (currentCoroutineContext().isActive && !listener.isClosed) {
            val socket = try {
                listener.accept()
            } catch (e: IOException) {
                break
            }
            if (!LanPolicy.isLanPeer(socket.inetAddress, allowLoopback = loopbackListener) || active.get() >= maxConnections) {
                runCatching { socket.close() }
                continue
            }
            active.incrementAndGet()
            synchronized(sockets) { sockets.add(socket) }
            scope.launch(Dispatchers.IO) {
                try {
                    serve(socket)
                } catch (_: Exception) {
                    // 连接层的任何异常都只影响这一条连接
                } finally {
                    synchronized(sockets) { sockets.remove(socket) }
                    active.decrementAndGet()
                    runCatching { socket.close() }
                }
            }
        }
    }

    private suspend fun serve(socket: Socket) {
        socket.soTimeout = readTimeoutMillis
        socket.tcpNoDelay = true
        val input = BufferedInputStream(socket.getInputStream(), 8192)
        val output = BufferedOutputStream(socket.getOutputStream(), 8192)
        val peer = socket.inetAddress.hostAddress.orEmpty()
        var served = 0
        while (served < MAX_REQUESTS_PER_CONNECTION) {
            val req = try {
                HttpParser.read(input) ?: return
            } catch (e: HttpParseException) {
                errorResponse(e.status, e.message ?: "请求不对").write(output, keepAlive = false)
                return
            } catch (e: IOException) {
                return
            }
            served++
            if (req.headers["host"]?.lowercase() !in allowedHosts) {
                errorResponse(403, "不认识这个访问地址").write(output, keepAlive = false)
                return
            }
            if (req.isWebSocketUpgrade) {
                serveWebSocket(socket, req, input, output)
                return
            }
            val response = api.handle(req, peer)
            response.write(output, req.keepAlive, headOnly = req.method == "HEAD")
            if (!req.keepAlive) return
        }
    }

    private suspend fun serveWebSocket(socket: Socket, req: HttpRequest, input: BufferedInputStream, output: OutputStream) {
        if (req.path != "/ws") return errorResponse(404, "没有这个接口").write(output, keepAlive = false)
        // 浏览器发起的连接带 Origin：必须和 Host 一致，并且本身也是允许的地址，挡住别的网页偷偷连过来
        val origin = req.headers["origin"]
        if (origin != null && (origin.substringAfter("://", "") != req.headers["host"] || origin.substringAfter("://", "").lowercase() !in allowedHosts)) {
            return errorResponse(403, "来源不被允许").write(output, keepAlive = false)
        }
        val handshake = try {
            WsCodec.handshakeResponse(req)
        } catch (e: HttpParseException) {
            return errorResponse(e.status, e.message ?: "握手不对").write(output, keepAlive = false)
        }
        output.write(handshake)
        output.flush()

        // 第一条消息必须是带令牌的 auth；令牌不放在地址里，避免被代理或浏览器历史记下
        socket.soTimeout = wsAuthTimeoutMillis
        val assembler = WsMessageAssembler(MAX_WS_MESSAGE)
        val clientId = try {
            val first = readTextMessage(input, output, assembler)
            val obj = Json.parseToJsonElement(first).jsonObject
            if (obj["type"]?.jsonPrimitive?.contentOrNull != "auth") null
            else auth.authenticate(obj["token"]?.jsonPrimitive?.contentOrNull)
        } catch (e: Exception) {
            null
        }
        if (clientId == null) {
            runCatching {
                output.write(WsCodec.encodeClose(WsCodec.CLOSE_POLICY, "未配对"))
                output.flush()
            }
            return
        }

        val conn = WsConnection(clientId)
        hub.add(conn)
        socket.soTimeout = wsIdleTimeoutMillis
        val parent = currentCoroutineContext()[Job]
        val writer = CoroutineScope(currentCoroutineContext() + Job(parent)).launch(Dispatchers.IO) {
            try {
                for (frame in conn.outbox) {
                    output.write(frame)
                    output.flush()
                }
            } catch (_: IOException) {
            } finally {
                // 写线程结束（发完 close 帧或出错）就断开，读线程随之退出
                runCatching { socket.close() }
            }
        }
        val pinger = CoroutineScope(currentCoroutineContext() + Job(parent)).launch {
            while (isActive) {
                delay(wsPingIntervalMillis)
                if (!auth.isValidClient(clientId)) conn.close(WsCodec.CLOSE_POLICY, "配对已被取消")
                else conn.outbox.trySend(WsCodec.encode(WsCodec.OP_PING))
            }
        }
        try {
            conn.outbox.trySend(WsCodec.encodeText(EventEncoder.simple("ready")))
            while (!conn.closed) {
                val text = try {
                    readTextMessage(input, output, assembler, conn)
                } catch (e: WsProtocolException) {
                    conn.close(e.closeCode, "协议错误")
                    break
                }
                handleClientMessage(conn, text)
            }
        } catch (_: IOException) {
            // 超时或对方断开
        } finally {
            hub.remove(conn)
            conn.close()
            pinger.cancel()
            // 给写线程一点时间把 close 帧发出去
            writer.join()
        }
    }

    /** 网页发来的消息只有 ping（保活）；其余忽略。 */
    private fun handleClientMessage(conn: WsConnection, text: String) {
        val type = try {
            Json.parseToJsonElement(text).jsonObject["type"]?.jsonPrimitive?.contentOrNull
        } catch (e: Exception) {
            null
        }
        if (type == "ping") conn.outbox.trySend(WsCodec.encodeText(EventEncoder.simple("pong")))
    }

    /**
     * 读一条完整的文字消息，中间的 ping/pong/close 顺手处理。
     * [conn] 为 null（还没认证）时直接写 output；认证后的回包都走 conn.outbox，保证只有一个写线程。
     */
    private fun readTextMessage(input: BufferedInputStream, output: OutputStream, assembler: WsMessageAssembler, conn: WsConnection? = null): String {
        while (true) {
            val frame = WsCodec.readFrame(input, MAX_WS_MESSAGE)
            when (frame.opcode) {
                WsCodec.OP_PING -> {
                    val pong = WsCodec.encode(WsCodec.OP_PONG, frame.payload)
                    if (conn != null) conn.outbox.trySend(pong) else { output.write(pong); output.flush() }
                }
                WsCodec.OP_PONG -> Unit
                WsCodec.OP_CLOSE -> {
                    conn?.close() ?: runCatching { output.write(WsCodec.encodeClose(WsCodec.CLOSE_NORMAL)); output.flush() }
                    throw IOException("对方关闭了连接")
                }
                else -> assembler.feed(frame)?.let { return it }
            }
        }
    }

    private fun errorResponse(status: Int, message: String) = HttpResponse(
        status,
        ProtocolJson.encodeToString(ErrorBody("bad_request", message)).toByteArray(Charsets.UTF_8),
        RemoteApi.JSON,
    )

    private fun hostLiteral(a: InetAddress): String =
        a.hostAddress.orEmpty().substringBefore('%').lowercase().let { if (it.contains(':')) "[$it]" else it }

    companion object {
        const val MAX_REQUESTS_PER_CONNECTION = 500
        const val MAX_WS_MESSAGE = 64 * 1024
    }
}
