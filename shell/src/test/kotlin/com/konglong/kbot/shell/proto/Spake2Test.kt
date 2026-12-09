package com.konglong.kbot.shell.proto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class Spake2Test {
    private val clientName = PairingConstants.CLIENT_NAME
    private val serverName = PairingConstants.SERVER_NAME

    private fun client(pw: String, entropy: Byte) =
        Spake2.begin(Spake2.Side.CLIENT, clientName, serverName, pw.toByteArray(), ByteArray(64) { entropy })

    private fun server(pw: String, entropy: Byte) =
        Spake2.begin(Spake2.Side.SERVER, serverName, clientName, pw.toByteArray(), ByteArray(64) { entropy })

    /** 双方各自算出的密钥。 */
    private fun run(clientPw: String, serverPw: String, ce: Byte = 1, se: Byte = 2): Pair<ByteArray, ByteArray> {
        val c = client(clientPw, ce)
        val s = server(serverPw, se)
        return c.complete(s.outbound) to s.complete(c.outbound)
    }

    @Test fun `口令相同则密钥相同，长度 64`() {
        val (a, b) = run("482913", "482913")
        assertEquals(64, a.size)
        assertContentEquals(a, b)
    }

    @Test fun `口令不同则密钥不同`() {
        val (a, b) = run("482913", "482914")
        assertFalse(a.contentEquals(b))
    }

    @Test fun `随机数不同则密钥不同，随机数相同则消息可复现`() {
        assertFalse(run("1", "1", 1, 2).first.contentEquals(run("1", "1", 3, 4).first))
        assertContentEquals(client("pw", 7).outbound, client("pw", 7).outbound)
        assertEquals(32, client("pw", 7).outbound.size)
    }

    @Test fun `客户端和服务端的消息不同，即使随机数和口令一样`() {
        assertFalse(client("pw", 5).outbound.contentEquals(server("pw", 5).outbound))
    }

    @Test fun `不合法的对方消息被拒绝，且只能完成一次`() {
        val c = client("pw", 1)
        assertFailsWith<IllegalArgumentException> { c.complete(ByteArray(10)) }
        assertFailsWith<IllegalArgumentException> { c.complete(ByteArray(32).also { it[0] = 2 }) }
        c.complete(server("pw", 2).outbound)
        assertFailsWith<IllegalStateException> { c.complete(server("pw", 2).outbound) }
    }

    @Test fun `随机数长度必须是 64`() {
        assertFailsWith<IllegalArgumentException> {
            Spake2.begin(Spake2.Side.CLIENT, clientName, serverName, byteArrayOf(1), ByteArray(32))
        }
    }

    @Test fun `两个固定点就是公开种子串推出来的点`() {
        assertEquals(Spake2.pointFromSeed(Spake2.SEED_FOR_CLIENT_POINT), Spake2.CLIENT_POINT)
        assertEquals(Spake2.pointFromSeed(Spake2.SEED_FOR_SERVER_POINT), Spake2.SERVER_POINT)
    }
}
