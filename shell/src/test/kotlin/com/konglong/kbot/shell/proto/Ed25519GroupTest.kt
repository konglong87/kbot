package com.konglong.kbot.shell.proto

import java.math.BigInteger
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Ed25519GroupTest {
    private val g = Ed25519Group

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    /** RFC 8032 第 5.1.5 节：SHA-512(种子) 的前 32 字节按小端取数，清低 3 位、清最高位、置次高位，再乘基点。 */
    private fun publicKeyOf(seedHex: String): String {
        val digest = MessageDigest.getInstance("SHA-512").digest(g.unhex(seedHex))
        val a = g.fromLe(digest.copyOf(32))
        val clamped = a.and(BigInteger.ONE.shiftLeft(254).subtract(BigInteger.valueOf(8))).or(BigInteger.ONE.shiftLeft(254))
        return hex(g.compress(g.multiply(g.BASE, clamped)))
    }

    @Test fun `RFC 8032 公开向量的种子对应公钥`() {
        val vectors = listOf(
            "9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60" to
                "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a",
            "4ccd089b28ff96da9db6c346ec114e0f5b8a319f35aba624da8cf6ed4fb8a6fb" to
                "3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c",
        )
        vectors.forEach { (seed, expected) -> assertEquals(expected, publicKeyOf(seed)) }
    }

    @Test fun `基点的 y 是 4 除以 5，编码是标准值`() {
        assertEquals(Fe.of(4) / Fe.of(5), g.BASE.y)
        assertEquals("58" + "66".repeat(31), hex(g.compress(g.BASE)))
    }

    @Test fun `基点乘群阶回到单位元，多一个则回到自身`() {
        assertEquals(g.IDENTITY, g.multiply(g.BASE, g.ORDER))
        assertEquals(g.BASE, g.multiply(g.BASE, g.ORDER + BigInteger.ONE))
    }

    @Test fun `窗口法标量乘与逐次相加一致`() {
        var running = g.IDENTITY
        for (k in 0..40) {
            assertEquals(running, g.multiply(g.BASE, BigInteger.valueOf(k.toLong())), "k=$k")
            running = g.add(running, g.BASE)
        }
    }

    @Test fun `单位元、负点与减法`() {
        val p = g.multiply(g.BASE, BigInteger.valueOf(987654321))
        assertEquals(p, g.add(p, g.IDENTITY))
        assertEquals(g.IDENTITY, g.add(p, g.negate(p)))
        assertEquals(g.IDENTITY, g.subtract(p, p))
    }

    @Test fun `标量乘对加法有分配律`() {
        val a = BigInteger("98765432123456789")
        val b = BigInteger("55555555555555555555")
        assertEquals(g.multiply(g.BASE, a + b), g.add(g.multiply(g.BASE, a), g.multiply(g.BASE, b)))
    }

    @Test fun `压缩后还原得到原来的点，x 奇偶两种都出现过`() {
        val points = (2L..12L).map { g.multiply(g.BASE, BigInteger.valueOf(it)) }
        points.forEach { assertEquals(it, g.decompress(g.compress(it))) }
        assertTrue(points.any { it.x.isOdd() } && points.any { !it.x.isOdd() })
    }

    @Test fun `非法编码被拒绝`() {
        assertNull(g.decompress(ByteArray(31)))
        assertNull(g.decompress(ByteArray(32).also { it[0] = 2 }))
        assertNull(g.decompress(ByteArray(32) { -1 }.also { it[31] = 0x7f }))
        assertNull(g.decompress(ByteArray(32).also { it[0] = 1; it[31] = 0x80.toByte() }))
    }

    @Test fun `小端转换往返`() {
        val n = BigInteger("deadbeefcafebabe0123456789", 16)
        assertEquals(n, g.fromLe(g.leBytes(n, 32)))
        assertEquals(listOf<Byte>(0x34, 0x12, 0, 0), g.leBytes(BigInteger.valueOf(0x1234), 4).toList())
    }
}
