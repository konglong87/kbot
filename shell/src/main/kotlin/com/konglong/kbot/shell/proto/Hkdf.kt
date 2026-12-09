package com.konglong.kbot.shell.proto

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** RFC 5869 的 HKDF，哈希固定为 SHA-256。 */
object Hkdf {
    private const val HASH_LEN = 32

    private fun hmac(key: ByteArray, vararg chunks: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        chunks.forEach(mac::update)
        return mac.doFinal()
    }

    fun extract(salt: ByteArray?, ikm: ByteArray): ByteArray =
        hmac(if (salt == null || salt.isEmpty()) ByteArray(HASH_LEN) else salt, ikm)

    fun expand(prk: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length in 0..255 * HASH_LEN) { "输出长度超出 HKDF 上限" }
        val okm = java.io.ByteArrayOutputStream()
        var block = ByteArray(0)
        var index = 1
        while (okm.size() < length) {
            block = hmac(prk, block, info, byteArrayOf(index.toByte()))
            okm.write(block)
            index++
        }
        return okm.toByteArray().copyOf(length)
    }

    fun derive(ikm: ByteArray, salt: ByteArray?, info: ByteArray, length: Int): ByteArray =
        expand(extract(salt, ikm), info, length)
}
