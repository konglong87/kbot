package com.konglong.kbot.shell.host

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class HostWireTest {
    /** 一对回环连接。 */
    private class Pair : AutoCloseable {
        private val listener = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val client = Socket("127.0.0.1", listener.localPort).apply { soTimeout = 5_000 }
        val server: Socket = listener.accept().apply { soTimeout = 5_000 }
        override fun close() { client.close(); server.close(); listener.close() }
    }

    /** 把读到的字节同时记下来。 */
    private class Tap(private val src: java.io.InputStream, val seen: ByteArrayOutputStream) : java.io.InputStream() {
        override fun read(): Int = src.read().also { if (it >= 0) seen.write(it) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = src.read(b, off, len).also { if (it > 0) seen.write(b, off, it) }
    }

    @Test fun `认证通过后能读出操作码和参数`() = Pair().use { p ->
        val got = CompletableFuture<HostWire.Request?>()
        thread {
            got.complete(HostWire.readRequest(DataInputStream(p.server.getInputStream()), DataOutputStream(p.server.getOutputStream()), "secret"))
        }
        val out = DataOutputStream(p.client.getOutputStream())
        HostWire.clientHandshake(DataInputStream(p.client.getInputStream()), out, "secret")
        HostWire.writeRequest(out, HostWire.OP_TAP) { writeInt(3); writeInt(10); writeInt(20) }
        val r = got.get(5, TimeUnit.SECONDS)
        assertNotNull(r)
        assertEquals(HostWire.OP_TAP, r.op)
        assertEquals(listOf(3, 10, 20), List(3) { r.input.readInt() })
    }

    @Test fun `口令不一致时双方都拒绝`() = Pair().use { p ->
        val got = CompletableFuture<HostWire.Request?>()
        thread {
            got.complete(runCatching { HostWire.readRequest(DataInputStream(p.server.getInputStream()), DataOutputStream(p.server.getOutputStream()), "secret") }.getOrNull())
        }
        assertFailsWith<HostWire.AuthException> {
            HostWire.clientHandshake(DataInputStream(p.client.getInputStream()), DataOutputStream(p.client.getOutputStream()), "wrong")
        }
        p.client.close()
        assertNull(got.get(5, TimeUnit.SECONDS))
    }

    @Test fun `魔数不对返回 null`() {
        val bad = DataInputStream(ByteArrayInputStream(ByteArray(64)))
        assertNull(HostWire.readRequest(bad, DataOutputStream(ByteArrayOutputStream()), "secret"))
    }

    /** 冒充者：占着端口、不知道口令，只会回一个推算出来的版本戳。 */
    @Test fun `不知道口令的假服务端被拒，应用没发出任何业务数据`() = Pair().use { p ->
        val afterHello = ByteArrayOutputStream()
        val done = CompletableFuture<Unit>()
        thread {
            val inp = DataInputStream(p.server.getInputStream())
            val out = DataOutputStream(p.server.getOutputStream())
            inp.readInt(); inp.readFully(ByteArray(HostWire.NONCE_BYTES))
            out.write(ByteArray(HostWire.NONCE_BYTES) { 1 })
            out.write(ByteArray(32) { 2 })
            out.writeUTF("1700000000-2")
            out.flush()
            try { afterHello.write(inp.readBytes()) } catch (_: IOException) { }
            done.complete(Unit)
        }
        val out = DataOutputStream(p.client.getOutputStream())
        assertFailsWith<HostWire.AuthException> {
            HostWire.clientHandshake(DataInputStream(p.client.getInputStream()), out, "secret")
        }
        p.client.close()
        done.get(5, TimeUnit.SECONDS)
        assertEquals(0, afterHello.size())
    }

    @Test fun `口令不出现在连接传输的字节里`() = Pair().use { p ->
        val token = "0123456789abcdef0123456789abcdef"
        val toServer = ByteArrayOutputStream()
        val toClient = ByteArrayOutputStream()
        val got = CompletableFuture<HostWire.Request?>()
        thread {
            got.complete(HostWire.readRequest(DataInputStream(Tap(p.server.getInputStream(), toServer)), DataOutputStream(p.server.getOutputStream()), token))
        }
        val out = DataOutputStream(p.client.getOutputStream())
        HostWire.clientHandshake(DataInputStream(Tap(p.client.getInputStream(), toClient)), out, token)
        HostWire.writeRequest(out, HostWire.OP_PING)
        got.get(5, TimeUnit.SECONDS)
        for (seen in listOf(toServer.toByteArray(), toClient.toByteArray())) {
            assertTrue(seen.isNotEmpty())
            assertFalse(String(seen, Charsets.ISO_8859_1).contains(token))
        }
    }

    @Test fun `响应成功带内容，失败带原因`() {
        val ok = ByteArrayOutputStream()
        HostWire.writeOk(DataOutputStream(ok)) { writeInt(42) }
        val okIn = DataInputStream(ByteArrayInputStream(ok.toByteArray()))
        HostWire.readStatus(okIn)
        assertEquals(42, okIn.readInt())

        val bad = ByteArrayOutputStream()
        HostWire.writeFail(DataOutputStream(bad), "虚拟屏建不出来")
        val e = assertFailsWith<IOException> { HostWire.readStatus(DataInputStream(ByteArrayInputStream(bad.toByteArray()))) }
        assertEquals("虚拟屏建不出来", e.message)
    }
}
