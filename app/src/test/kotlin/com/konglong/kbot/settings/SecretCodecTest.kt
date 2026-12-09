package com.konglong.kbot.settings

import javax.crypto.KeyGenerator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SecretCodecTest {
    private fun newKey() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val codec = SecretCodec(newKey())

    @Test
    fun `加密后能还原，密文里看不到明文`() {
        val sealed = codec.encrypt("a", "sk-ant-很长的密钥")
        assertTrue(!sealed.contains("sk-ant"))
        assertEquals("sk-ant-很长的密钥", codec.decrypt("a", sealed))
    }

    @Test
    fun `同样的明文每次密文不同`() {
        assertNotEquals(codec.encrypt("a", "x"), codec.encrypt("a", "x"))
    }

    @Test
    fun `条目名不对解不开`() {
        assertNull(codec.decrypt("b", codec.encrypt("a", "x")))
    }

    @Test
    fun `换了密钥解不开`() {
        assertNull(SecretCodec(newKey()).decrypt("a", codec.encrypt("a", "x")))
    }

    @Test
    fun `被篡改或乱码返回 null 而不是抛异常`() {
        val sealed = codec.encrypt("a", "hello")
        val broken = sealed.dropLast(6) + "AAAAAA"
        assertNull(codec.decrypt("a", broken))
        assertNull(codec.decrypt("a", "不是base64!"))
        assertNull(codec.decrypt("a", ""))
    }
}
