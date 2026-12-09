package com.konglong.kbot.shell.proto

import java.math.BigInteger
import java.security.interfaces.RSAPublicKey
import java.util.Base64

/** 把 RSA 公钥编码成 adb 认可的格式：524 字节结构体的 Base64，后面跟 " 用户名@主机名" 和结尾 0。 */
object AdbPublicKeyCodec {
    private const val KEY_WORDS = 64
    private const val KEY_BYTES = KEY_WORDS * 4

    /** 结构体：字数、n0inv、模数（小端）、R² mod n（小端）、公钥指数。 */
    fun struct(key: RSAPublicKey): ByteArray {
        require(key.modulus.bitLength() in (KEY_BYTES * 8 - 7)..(KEY_BYTES * 8)) { "adb 只认 2048 位 RSA" }
        val n = key.modulus
        val two32 = BigInteger.ONE.shiftLeft(32)
        val n0inv = n.mod(two32).modInverse(two32).negate().mod(two32)
        val rr = BigInteger.ONE.shiftLeft(KEY_BYTES * 8).pow(2).mod(n)
        val out = ByteArray(4 + 4 + KEY_BYTES * 2 + 4)
        putLe(out, 0, BigInteger.valueOf(KEY_WORDS.toLong()), 4)
        putLe(out, 4, n0inv, 4)
        putLe(out, 8, n, KEY_BYTES)
        putLe(out, 8 + KEY_BYTES, rr, KEY_BYTES)
        putLe(out, 8 + KEY_BYTES * 2, key.publicExponent, 4)
        return out
    }

    fun line(key: RSAPublicKey, label: String): ByteArray =
        (Base64.getEncoder().encodeToString(struct(key)) + " " + label + "\u0000").toByteArray(Charsets.US_ASCII)

    private fun putLe(dst: ByteArray, off: Int, v: BigInteger, size: Int) {
        val be = v.toByteArray()
        for (i in 0 until size) {
            val src = be.size - 1 - i
            if (src >= 0) dst[off + i] = be[src]
        }
    }
}
