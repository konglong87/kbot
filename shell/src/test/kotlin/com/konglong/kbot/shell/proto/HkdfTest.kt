package com.konglong.kbot.shell.proto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class HkdfTest {
    private fun hex(s: String) = Ed25519Group.unhex(s)
    private fun toHex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    @Test fun `RFC 5869 A_1 基本情形`() {
        val ikm = ByteArray(22) { 0x0b }
        val salt = hex("000102030405060708090a0b0c")
        val info = hex("f0f1f2f3f4f5f6f7f8f9")
        assertEquals("077709362c2e32df0ddc3f0dc47bba6390b6c73bb50f9c3122ec844ad7c2b3e5", toHex(Hkdf.extract(salt, ikm)))
        assertEquals(
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
            toHex(Hkdf.derive(ikm, salt, info, 42)),
        )
    }

    @Test fun `RFC 5869 A_3 空 salt 和空 info`() {
        val ikm = ByteArray(22) { 0x0b }
        assertEquals(
            "8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8",
            toHex(Hkdf.derive(ikm, null, ByteArray(0), 42)),
        )
    }

    @Test fun `输出长度超限报错`() {
        assertFailsWith<IllegalArgumentException> { Hkdf.expand(ByteArray(32), ByteArray(0), 255 * 32 + 1) }
    }
}
