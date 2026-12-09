package com.konglong.kbot.shell.proto

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * adb 配对握手用的 SPAKE2：群是 edwards25519，哈希是 SHA-512，行为与设备端 BoringSSL 的 Ed25519 变体一致。
 * 一次握手分两步：[begin] 产出要发给对方的 32 字节消息，拿到对方消息后 [Started.complete] 算出 64 字节共享密钥。
 */
object Spake2 {
    enum class Side { CLIENT, SERVER }

    /** 双方约定的两个固定点，由公开种子串推出。 */
    const val SEED_FOR_CLIENT_POINT = "edwards25519 point generation seed (M)"
    const val SEED_FOR_SERVER_POINT = "edwards25519 point generation seed (N)"

    internal val CLIENT_POINT: CurvePoint = pointFromHex("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e")
    internal val SERVER_POINT: CurvePoint = pointFromHex("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778")

    private fun pointFromHex(h: String) = requireNotNull(Ed25519Group.decompress(Ed25519Group.unhex(h)))

    /** 反复取 SHA-256，直到摘要能当作曲线上的压缩点。 */
    internal fun pointFromSeed(seed: String): CurvePoint {
        val sha = MessageDigest.getInstance("SHA-256")
        var digest = sha.digest(seed.toByteArray(Charsets.US_ASCII))
        var found = Ed25519Group.decompress(digest)
        while (found == null) {
            digest = sha.digest(digest)
            found = Ed25519Group.decompress(digest)
        }
        return found
    }

    fun begin(
        side: Side,
        ownName: ByteArray,
        peerName: ByteArray,
        password: ByteArray,
        entropy: ByteArray = ByteArray(64).also { SecureRandom().nextBytes(it) },
    ): Started {
        require(entropy.size == 64) { "需要 64 字节随机数" }
        val order = Ed25519Group.ORDER
        // 私钥乘 8，这样对方点里的小阶成分会被清掉
        val secret = Ed25519Group.fromLe(entropy).mod(order).shiftLeft(3)
        val pwHash = MessageDigest.getInstance("SHA-512").digest(password)
        val w = alignToCofactor(Ed25519Group.fromLe(pwHash).mod(order))
        val ownBlinder = if (side == Side.CLIENT) CLIENT_POINT else SERVER_POINT
        val peerBlinder = if (side == Side.CLIENT) SERVER_POINT else CLIENT_POINT
        val published = Ed25519Group.add(Ed25519Group.multiply(Ed25519Group.BASE, secret), Ed25519Group.multiply(ownBlinder, w))
        return Started(side, ownName, peerName, secret, w, pwHash, peerBlinder, Ed25519Group.compress(published))
    }

    /** 给 [s] 加上若干个群阶，使结果是 8 的倍数（设备端的实现就是这么做的）。阶模 8 为 5，其逆元也是 5。 */
    private fun alignToCofactor(s: BigInteger): BigInteger {
        val eight = BigInteger.valueOf(8)
        val k = (eight - s.mod(eight)).multiply(BigInteger.valueOf(5)).mod(eight)
        return s + Ed25519Group.ORDER * k
    }

    class Started internal constructor(
        private val side: Side,
        private val ownName: ByteArray,
        private val peerName: ByteArray,
        private val secret: BigInteger,
        private val w: BigInteger,
        private val pwHash: ByteArray,
        private val peerBlinder: CurvePoint,
        /** 要发给对方的 32 字节消息。 */
        val outbound: ByteArray,
    ) {
        private var used = false

        /** 对方的点不合法时抛 [IllegalArgumentException]。 */
        fun complete(inbound: ByteArray): ByteArray {
            check(!used) { "握手已经完成过" }
            require(inbound.size == 32) { "对方消息必须是 32 字节" }
            val peerPublished = requireNotNull(Ed25519Group.decompress(inbound)) { "对方的点不在曲线上" }
            val unblinded = Ed25519Group.subtract(peerPublished, Ed25519Group.multiply(peerBlinder, w))
            val k = Ed25519Group.compress(Ed25519Group.multiply(unblinded, secret))
            val clientFirst = side == Side.CLIENT
            val parts = listOf(
                if (clientFirst) ownName else peerName,
                if (clientFirst) peerName else ownName,
                if (clientFirst) outbound else inbound,
                if (clientFirst) inbound else outbound,
                k,
                pwHash,
            )
            used = true
            return transcriptDigest(parts)
        }
    }

    /** 逐段喂给 SHA-512，每段前面是 8 字节小端长度。 */
    private fun transcriptDigest(parts: List<ByteArray>): ByteArray {
        val sha = MessageDigest.getInstance("SHA-512")
        for (p in parts) {
            sha.update(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(p.size.toLong()).array())
            sha.update(p)
        }
        return sha.digest()
    }
}
