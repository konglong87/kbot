package com.konglong.kbot.shell.proto

import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.time.ZonedDateTime
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IdentityCodecTest {
    private val keyPair by lazy { KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair() }

    @Test fun `adb 公钥结构 524 字节，n0inv 满足 n·n0inv ≡ -1 (mod 2^32)`() {
        val key = keyPair.public as RSAPublicKey
        val s = AdbPublicKeyCodec.struct(key)
        assertEquals(524, s.size)
        fun le(off: Int, len: Int) = BigInteger(1, s.copyOfRange(off, off + len).reversedArray())
        assertEquals(64, le(0, 4).toInt())
        val two32 = BigInteger.ONE.shiftLeft(32)
        assertEquals(two32 - BigInteger.ONE, (key.modulus.mod(two32) * le(4, 4)).mod(two32))
        assertEquals(key.modulus, le(8, 256))
        assertEquals(BigInteger.ONE.shiftLeft(4096).mod(key.modulus), le(8 + 256, 256))
        assertEquals(65537, le(8 + 512, 4).toInt())
    }

    @Test fun `公钥行是 Base64 加标签并以 0 结尾`() {
        val line = AdbPublicKeyCodec.line(keyPair.public as RSAPublicKey, "kbot@phone")
        val text = String(line, Charsets.US_ASCII)
        assertTrue(text.endsWith(" kbot@phone\u0000"))
        assertEquals(524, Base64.getDecoder().decode(text.substringBefore(' ')).size)
    }

    @Test fun `自签证书能被标准库解析并验签`() {
        val now = ZonedDateTime.now()
        val cert = SelfSignedCert.create(keyPair, "kbot", now.minusDays(1), now.plusYears(30), BigInteger.valueOf(1))
        cert.verify(keyPair.public)
        cert.checkValidity()
        assertEquals("CN=kbot", cert.subjectX500Principal.name)
        assertEquals(keyPair.public, cert.publicKey)
        assertEquals("SHA256withRSA", cert.sigAlgName)
    }
}
