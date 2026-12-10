package com.konglong.kbot.remote.net

import java.io.EOFException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Base64

/** WebSocket 一帧。 */
class WsFrame(val opcode: Int, val payload: ByteArray, val fin: Boolean = true) {
    val isControl: Boolean get() = opcode >= 0x8
}

class WsProtocolException(message: String, val closeCode: Int = WsCodec.CLOSE_PROTOCOL_ERROR) : Exception(message)

/** RFC 6455 的握手和帧编解码。服务端发的帧不加掩码，收到的客户端帧必须带掩码。 */
object WsCodec {
    const val OP_CONTINUATION = 0x0
    const val OP_TEXT = 0x1
    const val OP_BINARY = 0x2
    const val OP_CLOSE = 0x8
    const val OP_PING = 0x9
    const val OP_PONG = 0xA

    const val CLOSE_NORMAL = 1000
    const val CLOSE_PROTOCOL_ERROR = 1002
    const val CLOSE_POLICY = 1008
    const val CLOSE_TOO_BIG = 1009

    private const val GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

    fun acceptKey(clientKey: String): String {
        val sha1 = MessageDigest.getInstance("SHA-1").digest((clientKey.trim() + GUID).toByteArray(Charsets.ISO_8859_1))
        return Base64.getEncoder().encodeToString(sha1)
    }

    /** 握手请求合法就返回 101 响应的字节；否则抛 [HttpParseException]。 */
    fun handshakeResponse(req: HttpRequest): ByteArray {
        if (req.method != "GET") throw HttpParseException(405, "WebSocket 只能用 GET 握手")
        if (req.headers["sec-websocket-version"] != "13") throw HttpParseException(426, "只支持 WebSocket 版本 13")
        val key = req.headers["sec-websocket-key"] ?: throw HttpParseException(400, "缺少 Sec-WebSocket-Key")
        val decoded = try { Base64.getDecoder().decode(key.trim()) } catch (e: IllegalArgumentException) { null }
        if (decoded == null || decoded.size != 16) throw HttpParseException(400, "Sec-WebSocket-Key 不对")
        return ("HTTP/1.1 101 Switching Protocols\r\n" +
            "Upgrade: websocket\r\n" +
            "Connection: Upgrade\r\n" +
            "Sec-WebSocket-Accept: ${acceptKey(key)}\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
    }

    /** 服务端 → 客户端：不加掩码。 */
    fun encode(opcode: Int, payload: ByteArray = ByteArray(0), fin: Boolean = true): ByteArray {
        val len = payload.size
        val headerLen = when {
            len < 126 -> 2
            len <= 0xFFFF -> 4
            else -> 10
        }
        val out = ByteArray(headerLen + len)
        out[0] = ((if (fin) 0x80 else 0) or opcode).toByte()
        when {
            len < 126 -> out[1] = len.toByte()
            len <= 0xFFFF -> {
                out[1] = 126
                out[2] = (len shr 8).toByte()
                out[3] = len.toByte()
            }
            else -> {
                out[1] = 127
                // 高 4 字节恒为 0，长度不会超过 Int
                out[6] = (len shr 24).toByte()
                out[7] = (len shr 16).toByte()
                out[8] = (len shr 8).toByte()
                out[9] = len.toByte()
            }
        }
        payload.copyInto(out, headerLen)
        return out
    }

    fun encodeText(text: String): ByteArray = encode(OP_TEXT, text.toByteArray(Charsets.UTF_8))

    fun encodeClose(code: Int, reason: String = ""): ByteArray {
        val r = reason.toByteArray(Charsets.UTF_8).let { if (it.size > 120) it.copyOf(120) else it }
        val payload = ByteArray(2 + r.size)
        payload[0] = (code shr 8).toByte()
        payload[1] = code.toByte()
        r.copyInto(payload, 2)
        return encode(OP_CLOSE, payload)
    }

    /** 读一帧（客户端 → 服务端，必须有掩码）。负载超过 [maxPayload] 抛 1009。 */
    fun readFrame(input: InputStream, maxPayload: Int): WsFrame {
        val b0 = input.readOrThrow()
        val b1 = input.readOrThrow()
        val fin = b0 and 0x80 != 0
        if (b0 and 0x70 != 0) throw WsProtocolException("不支持扩展位")
        val opcode = b0 and 0x0F
        if (opcode !in listOf(OP_CONTINUATION, OP_TEXT, OP_BINARY, OP_CLOSE, OP_PING, OP_PONG)) throw WsProtocolException("未知帧类型")
        if (b1 and 0x80 == 0) throw WsProtocolException("客户端的帧必须带掩码")
        var len = (b1 and 0x7F).toLong()
        if (len == 126L) {
            len = (input.readOrThrow().toLong() shl 8) or input.readOrThrow().toLong()
        } else if (len == 127L) {
            len = 0
            repeat(8) { len = (len shl 8) or input.readOrThrow().toLong() }
            if (len < 0) throw WsProtocolException("长度不对")
        }
        val control = opcode >= 0x8
        if (control && (len > 125 || !fin)) throw WsProtocolException("控制帧不能分片或超过 125 字节")
        if (len > maxPayload) throw WsProtocolException("消息太大", CLOSE_TOO_BIG)
        val mask = ByteArray(4)
        readFully(input, mask)
        val payload = ByteArray(len.toInt())
        readFully(input, payload)
        for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
        return WsFrame(opcode, payload, fin)
    }

    private fun InputStream.readOrThrow(): Int = read().also { if (it < 0) throw EOFException() }

    private fun readFully(input: InputStream, buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val r = input.read(buf, off, buf.size - off)
            if (r < 0) throw EOFException()
            off += r
        }
    }
}

/**
 * 把分片的帧拼成完整的文字消息。控制帧（ping/pong/close）原样交给调用方，不影响正在拼的消息。
 * 二进制消息不接收。
 */
class WsMessageAssembler(private val maxMessage: Int) {
    private var buffer: java.io.ByteArrayOutputStream? = null

    /** 返回拼好的文字；还没拼完返回 null。控制帧由调用方先处理，不要传进来。 */
    fun feed(frame: WsFrame): String? {
        when (frame.opcode) {
            WsCodec.OP_TEXT -> {
                if (buffer != null) throw WsProtocolException("上一条消息还没发完")
                buffer = java.io.ByteArrayOutputStream()
            }
            WsCodec.OP_CONTINUATION -> if (buffer == null) throw WsProtocolException("没有可以接续的消息")
            WsCodec.OP_BINARY -> throw WsProtocolException("不接收二进制消息", WsCodec.CLOSE_POLICY)
            else -> throw IllegalArgumentException("控制帧不应该交给拼装器")
        }
        val buf = buffer!!
        if (buf.size() + frame.payload.size > maxMessage) throw WsProtocolException("消息太大", WsCodec.CLOSE_TOO_BIG)
        buf.write(frame.payload)
        if (!frame.fin) return null
        buffer = null
        val decoder = Charsets.UTF_8.newDecoder()
        return try {
            decoder.decode(java.nio.ByteBuffer.wrap(buf.toByteArray())).toString()
        } catch (e: java.nio.charset.CharacterCodingException) {
            throw WsProtocolException("文字不是合法的 UTF-8", 1007)
        }
    }
}
