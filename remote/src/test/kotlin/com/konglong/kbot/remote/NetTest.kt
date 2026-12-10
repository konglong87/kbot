package com.konglong.kbot.remote

import com.konglong.kbot.remote.net.HttpParseException
import com.konglong.kbot.remote.net.HttpParser
import com.konglong.kbot.remote.net.HttpRequest
import com.konglong.kbot.remote.net.HttpResponse
import com.konglong.kbot.remote.net.LanPolicy
import com.konglong.kbot.remote.net.WsCodec
import com.konglong.kbot.remote.net.WsFrame
import com.konglong.kbot.remote.net.WsMessageAssembler
import com.konglong.kbot.remote.net.WsProtocolException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun parse(raw: String, maxBody: Int = 1024): HttpRequest? =
    HttpParser.read(ByteArrayInputStream(raw.replace("\n", "\r\n").toByteArray(Charsets.ISO_8859_1)), maxBody)

class HttpParserTest {
    @Test fun `解析 GET 请求和查询参数`() {
        val r = parse("GET /api/sessions?archived=only&q=%E4%BD%A0%E5%A5%BD+a HTTP/1.1\nHost: x\nAuthorization: Bearer abc.def\n\n")!!
        assertEquals("GET", r.method)
        assertEquals("/api/sessions", r.path)
        assertEquals("only", r.query["archived"])
        assertEquals("你好 a", r.query["q"])
        assertEquals("abc.def", r.bearerToken)
        assertTrue(r.keepAlive)
    }

    @Test fun `解析带 body 的 POST`() {
        val r = parse("POST /api/pair HTTP/1.1\nContent-Length: 9\nContent-Type: application/json\n\n{\"a\":\"b\"}")!!
        assertEquals("""{"a":"b"}""", r.body.toString(Charsets.UTF_8))
    }

    @Test fun `路径里的加号保持原样 而查询里的加号是空格`() {
        val r = parse("GET /a+b?x=a+b HTTP/1.1\n\n")!!
        assertEquals("/a+b", r.path)
        assertEquals("a b", r.query["x"])
    }

    @Test fun `连接一开始就关了返回 null`() {
        assertNull(HttpParser.read(ByteArrayInputStream(ByteArray(0))))
    }

    @Test fun `读到一半断开抛 EOF`() {
        assertFailsWith<EOFException> { parse("GET / HTTP/1.1\nHost: x\n") }
        assertFailsWith<EOFException> { parse("POST / HTTP/1.1\nContent-Length: 10\n\nabc") }
    }

    @Test fun `坏请求`() {
        assertEquals(400, assertFailsWith<HttpParseException> { parse("GET /\n\n") }.status)
        assertEquals(400, assertFailsWith<HttpParseException> { parse("GET x HTTP/1.1\n\n") }.status)
        assertEquals(400, assertFailsWith<HttpParseException> { parse("get / HTTP/1.1\n\n") }.status)
        assertEquals(505, assertFailsWith<HttpParseException> { parse("GET / HTTP/2\n\n") }.status)
        assertEquals(400, assertFailsWith<HttpParseException> { parse("GET / HTTP/1.1\nbadheader\n\n") }.status)
        assertEquals(400, assertFailsWith<HttpParseException> { parse("GET /%zz HTTP/1.1\n\n") }.status)
        assertEquals(400, assertFailsWith<HttpParseException> { parse("GET /%00 HTTP/1.1\n\n") }.status)
    }

    @Test fun `Content-Length 必须是数字且不能冲突`() {
        assertEquals(400, assertFailsWith<HttpParseException> { parse("POST / HTTP/1.1\nContent-Length: -1\n\n") }.status)
        assertEquals(400, assertFailsWith<HttpParseException> { parse("POST / HTTP/1.1\nContent-Length: 1\nContent-Length: 2\n\nab") }.status)
    }

    @Test fun `body 超限 分块上传 头部过多 行过长`() {
        assertEquals(413, assertFailsWith<HttpParseException> { parse("POST / HTTP/1.1\nContent-Length: 2000\n\n", maxBody = 1024) }.status)
        assertEquals(501, assertFailsWith<HttpParseException> { parse("POST / HTTP/1.1\nTransfer-Encoding: chunked\n\n") }.status)
        val many = (1..70).joinToString("\n") { "H$it: v" }
        assertEquals(431, assertFailsWith<HttpParseException> { parse("GET / HTTP/1.1\n$many\n\n") }.status)
        assertEquals(414, assertFailsWith<HttpParseException> { parse("GET /" + "a".repeat(9000) + " HTTP/1.1\n\n") }.status)
    }

    @Test fun `keep-alive 规则`() {
        assertFalse(parse("GET / HTTP/1.1\nConnection: close\n\n")!!.keepAlive)
        assertFalse(parse("GET / HTTP/1.0\n\n")!!.keepAlive)
        assertTrue(parse("GET / HTTP/1.0\nConnection: keep-alive\n\n")!!.keepAlive)
    }

    @Test fun `识别 WebSocket 升级`() {
        val r = parse("GET /ws HTTP/1.1\nUpgrade: websocket\nConnection: keep-alive, Upgrade\n\n")!!
        assertTrue(r.isWebSocketUpgrade)
        assertFalse(parse("GET /ws HTTP/1.1\nUpgrade: websocket\n\n")!!.isWebSocketUpgrade)
    }

    @Test fun `响应带上长度和安全头`() {
        val out = ByteArrayOutputStream()
        HttpResponse(200, "hi".toByteArray(), "text/plain").write(out, keepAlive = false)
        val s = out.toString(Charsets.ISO_8859_1)
        assertTrue(s.startsWith("HTTP/1.1 200 OK\r\n"))
        assertTrue("Content-Length: 2\r\n" in s)
        assertTrue("Connection: close\r\n" in s)
        assertTrue("Cache-Control: no-store\r\n" in s)
        assertTrue(s.endsWith("\r\n\r\nhi"))
    }

    @Test fun `响应头里不能夹换行`() {
        assertFailsWith<IllegalArgumentException> {
            HttpResponse(200, headers = mapOf("X" to "a\r\nSet-Cookie: x")).write(ByteArrayOutputStream(), true)
        }
    }

    @Test fun `HEAD 响应不带 body`() {
        val out = ByteArrayOutputStream()
        HttpResponse(200, "hello".toByteArray(), "text/plain").write(out, true, headOnly = true)
        assertTrue("Content-Length: 5" in out.toString(Charsets.ISO_8859_1))
        assertFalse(out.toString(Charsets.ISO_8859_1).endsWith("hello"))
    }
}

/** 客户端发的帧：加掩码。 */
fun clientFrame(opcode: Int, payload: ByteArray, fin: Boolean = true, mask: ByteArray = byteArrayOf(1, 2, 3, 4)): ByteArray {
    val out = ByteArrayOutputStream()
    out.write((if (fin) 0x80 else 0) or opcode)
    val len = payload.size
    when {
        len < 126 -> out.write(0x80 or len)
        len <= 0xFFFF -> { out.write(0x80 or 126); out.write(len shr 8); out.write(len and 0xFF) }
        else -> { out.write(0x80 or 127); repeat(4) { out.write(0) }; out.write(len shr 24); out.write(len shr 16 and 0xFF); out.write(len shr 8 and 0xFF); out.write(len and 0xFF) }
    }
    out.write(mask)
    payload.forEachIndexed { i, b -> out.write(b.toInt() xor mask[i and 3].toInt()) }
    return out.toByteArray()
}

class WebSocketTest {
    @Test fun `握手的 accept 值符合 RFC 示例`() {
        assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", WsCodec.acceptKey("dGhlIHNhbXBsZSBub25jZQ=="))
    }

    private fun upgrade(extra: String = "") = parse(
        "GET /ws HTTP/1.1\nHost: x\nUpgrade: websocket\nConnection: Upgrade\nSec-WebSocket-Version: 13\n" +
            "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\n$extra\n",
    )!!

    @Test fun `握手响应`() {
        val s = WsCodec.handshakeResponse(upgrade()).toString(Charsets.ISO_8859_1)
        assertTrue(s.startsWith("HTTP/1.1 101"))
        assertTrue("Sec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo=" in s)
    }

    @Test fun `握手缺 key 或版本不对被拒`() {
        val noKey = parse("GET /ws HTTP/1.1\nUpgrade: websocket\nConnection: Upgrade\nSec-WebSocket-Version: 13\n\n")!!
        assertEquals(400, assertFailsWith<HttpParseException> { WsCodec.handshakeResponse(noKey) }.status)
        val badKey = parse("GET /ws HTTP/1.1\nUpgrade: websocket\nConnection: Upgrade\nSec-WebSocket-Version: 13\nSec-WebSocket-Key: abc\n\n")!!
        assertEquals(400, assertFailsWith<HttpParseException> { WsCodec.handshakeResponse(badKey) }.status)
        val v8 = parse("GET /ws HTTP/1.1\nSec-WebSocket-Version: 8\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\n\n")!!
        assertEquals(426, assertFailsWith<HttpParseException> { WsCodec.handshakeResponse(v8) }.status)
    }

    @Test fun `服务端帧编码 三种长度`() {
        for (n in listOf(0, 5, 125, 126, 300, 65535, 65536, 70000)) {
            val payload = ByteArray(n) { (it % 251).toByte() }
            val enc = WsCodec.encode(WsCodec.OP_BINARY, payload)
            val headerLen = if (n < 126) 2 else if (n <= 0xFFFF) 4 else 10
            assertEquals(headerLen + n, enc.size, "n=$n")
            assertEquals(0x82, enc[0].toInt() and 0xFF)
            assertContentEquals(payload, enc.copyOfRange(headerLen, enc.size))
        }
    }

    @Test fun `读客户端帧并解掩码`() {
        for (n in listOf(0, 7, 125, 126, 1000, 65535, 65536)) {
            val payload = ByteArray(n) { (it * 7).toByte() }
            val f = WsCodec.readFrame(ByteArrayInputStream(clientFrame(WsCodec.OP_TEXT, payload)), 1 shl 20)
            assertEquals(WsCodec.OP_TEXT, f.opcode)
            assertTrue(f.fin)
            assertContentEquals(payload, f.payload, "n=$n")
        }
    }

    @Test fun `没掩码的客户端帧是协议错误`() {
        val bad = WsCodec.encode(WsCodec.OP_TEXT, "hi".toByteArray())
        assertFailsWith<WsProtocolException> { WsCodec.readFrame(ByteArrayInputStream(bad), 100) }
    }

    @Test fun `超长负载 保留位 控制帧分片 未知类型都拒绝`() {
        assertEquals(WsCodec.CLOSE_TOO_BIG, assertFailsWith<WsProtocolException> {
            WsCodec.readFrame(ByteArrayInputStream(clientFrame(WsCodec.OP_TEXT, ByteArray(200))), 100)
        }.closeCode)
        val rsv = clientFrame(WsCodec.OP_TEXT, byteArrayOf(1)).also { it[0] = (it[0].toInt() or 0x40).toByte() }
        assertFailsWith<WsProtocolException> { WsCodec.readFrame(ByteArrayInputStream(rsv), 100) }
        assertFailsWith<WsProtocolException> { WsCodec.readFrame(ByteArrayInputStream(clientFrame(WsCodec.OP_PING, byteArrayOf(), fin = false)), 100) }
        assertFailsWith<WsProtocolException> { WsCodec.readFrame(ByteArrayInputStream(clientFrame(WsCodec.OP_PING, ByteArray(126))), 1000) }
        assertFailsWith<WsProtocolException> { WsCodec.readFrame(ByteArrayInputStream(clientFrame(0x3, byteArrayOf())), 100) }
    }

    @Test fun `读到一半断开抛 EOF`() {
        val f = clientFrame(WsCodec.OP_TEXT, ByteArray(50))
        assertFailsWith<EOFException> { WsCodec.readFrame(ByteArrayInputStream(f.copyOf(20)), 100) }
    }

    @Test fun `close 帧编码`() {
        val f = WsCodec.encodeClose(1008, "未配对")
        assertEquals(WsCodec.OP_CLOSE, f[0].toInt() and 0x0F)
        assertEquals(1008, ((f[2].toInt() and 0xFF) shl 8) or (f[3].toInt() and 0xFF))
    }

    @Test fun `分片消息拼成一条`() {
        // 「你好」的 UTF-8 字节拆在两帧里，第一帧停在「好」的中间
        val bytes = "你好".toByteArray()
        val b = WsMessageAssembler(1000)
        assertNull(b.feed(WsFrame(WsCodec.OP_TEXT, bytes.copyOfRange(0, 2), fin = false)))
        assertEquals("你好", b.feed(WsFrame(WsCodec.OP_CONTINUATION, bytes.copyOfRange(2, bytes.size), fin = true)))
    }

    @Test fun `拼装器的错误情形`() {
        assertFailsWith<WsProtocolException> { WsMessageAssembler(10).feed(WsFrame(WsCodec.OP_CONTINUATION, byteArrayOf(1))) }
        assertEquals(WsCodec.CLOSE_POLICY, assertFailsWith<WsProtocolException> { WsMessageAssembler(10).feed(WsFrame(WsCodec.OP_BINARY, byteArrayOf(1))) }.closeCode)
        assertEquals(WsCodec.CLOSE_TOO_BIG, assertFailsWith<WsProtocolException> { WsMessageAssembler(3).feed(WsFrame(WsCodec.OP_TEXT, ByteArray(4))) }.closeCode)
        assertEquals(1007, assertFailsWith<WsProtocolException> { WsMessageAssembler(10).feed(WsFrame(WsCodec.OP_TEXT, byteArrayOf(0xC3.toByte()))) }.closeCode)
        val a = WsMessageAssembler(10)
        a.feed(WsFrame(WsCodec.OP_TEXT, byteArrayOf(65), fin = false))
        assertFailsWith<WsProtocolException> { a.feed(WsFrame(WsCodec.OP_TEXT, byteArrayOf(66))) }
    }
}

class LanPolicyTest {
    private fun ip(s: String) = InetAddress.getByName(s)

    @Test fun `局域网地址放行`() {
        for (a in listOf("192.168.1.20", "10.0.0.5", "172.16.3.4", "172.31.255.1", "169.254.10.2", "fe80::1", "fd12:3456::1")) {
            assertTrue(LanPolicy.isLanPeer(ip(a)), a)
        }
    }

    @Test fun `公网和特殊地址拒绝`() {
        for (a in listOf("8.8.8.8", "100.64.1.1", "172.32.0.1", "1.1.1.1", "0.0.0.0", "224.0.0.1", "2001:4860:4860::8888", "ff02::1")) {
            assertFalse(LanPolicy.isLanPeer(ip(a)), a)
        }
    }

    @Test fun `回环地址只在显式允许时放行`() {
        assertFalse(LanPolicy.isLanPeer(ip("127.0.0.1")))
        assertTrue(LanPolicy.isLanPeer(ip("127.0.0.1"), allowLoopback = true))
        assertFalse(LanPolicy.isLanPeer(ip("::1")))
    }

    @Test fun `挑 Wi-Fi 地址`() {
        assertEquals("192.168.1.9", LanPolicy.pickLanAddress(listOf(ip("fe80::1"), ip("127.0.0.1"), ip("192.168.1.9")))?.hostAddress)
        assertNull(LanPolicy.pickLanAddress(listOf(ip("fe80::1"), ip("8.8.8.8"))))
    }
}
