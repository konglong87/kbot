package com.konglong.kbot.shell.proto

import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 配对时 SPAKE2 之后的加密层：AES-128-GCM，密钥是共享密钥经 HKDF 导出的 16 字节。
 * 发送和接收各是一条「车道」，各有一个从 0 开始的计数器，计数器的小端 8 字节放进 12 字节 nonce 的前部。
 * 没有附加认证数据，16 字节认证标签跟在密文后面。
 */
class SealedChannel(sharedSecret: ByteArray) {
    private val outbound: Lane
    private val inbound: Lane

    init {
        val key = SecretKeySpec(Hkdf.derive(sharedSecret, null, "adb pairing_auth aes-128-gcm key".toByteArray(Charsets.US_ASCII), 16), "AES")
        outbound = Lane(Cipher.ENCRYPT_MODE, key)
        inbound = Lane(Cipher.DECRYPT_MODE, key)
    }

    fun seal(plain: ByteArray): ByteArray = outbound.run(plain)

    /** 标签对不上（口令不一致或被篡改）抛 [java.security.GeneralSecurityException]。 */
    fun open(sealed: ByteArray): ByteArray = inbound.run(sealed)

    private class Lane(private val mode: Int, private val key: SecretKey) {
        private var next = 0L

        fun run(input: ByteArray): ByteArray {
            val nonce = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            nonce.putLong(next++)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(mode, key, GCMParameterSpec(128, nonce.array()))
            val result = ByteBuffer.allocate(cipher.getOutputSize(input.size))
            val length = cipher.doFinal(ByteBuffer.wrap(input), result)
            return result.array().copyOf(length)
        }
    }
}
