package com.konglong.kbot.shell.proto

import java.math.BigInteger
import java.security.KeyPair
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * 用一棵很小的 DER 节点树拼出自签 X.509 证书（RSA + SHA-256，v3 但不带扩展）。
 * 设备端做 TLS 双向认证时只看证书里的公钥，所以不需要证书库。
 */
object SelfSignedCert {

    fun create(keys: KeyPair, commonName: String, from: ZonedDateTime, until: ZonedDateTime, serial: BigInteger): X509Certificate {
        val algorithm = Der.Sequence(Der.ObjectId(SHA256_WITH_RSA), Der.Null)
        val subject = Der.Sequence(Der.Set(Der.Sequence(Der.ObjectId(COMMON_NAME), Der.Utf8(commonName))))
        val tbs = Der.Sequence(
            Der.Explicit(0, Der.Integer(BigInteger.TWO)),
            Der.Integer(serial),
            algorithm,
            subject,
            Der.Sequence(Der.Moment(from), Der.Moment(until)),
            subject,
            Der.Raw(keys.public.encoded),
        )
        val tbsBytes = tbs.encode()
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(keys.private)
            update(tbsBytes)
            sign()
        }
        val whole = Der.Sequence(Der.Raw(tbsBytes), algorithm, Der.BitString(signature)).encode()
        return CertificateFactory.getInstance("X.509").generateCertificate(whole.inputStream()) as X509Certificate
    }

    private val SHA256_WITH_RSA = intArrayOf(1, 2, 840, 113549, 1, 1, 11)
    private val COMMON_NAME = intArrayOf(2, 5, 4, 3)

    private sealed class Der {
        abstract fun encode(): ByteArray

        protected fun wrap(tag: Int, body: ByteArray) = byteArrayOf(tag.toByte()) + lengthOf(body.size) + body

        protected fun all(items: Array<out Der>) = items.fold(ByteArray(0)) { acc, d -> acc + d.encode() }

        class Sequence(private vararg val items: Der) : Der() {
            override fun encode() = wrap(0x30, all(items))
        }

        class Set(private vararg val items: Der) : Der() {
            override fun encode() = wrap(0x31, all(items))
        }

        class Explicit(private val number: Int, private val inner: Der) : Der() {
            override fun encode() = wrap(0xa0 or number, inner.encode())
        }

        class Integer(private val value: BigInteger) : Der() {
            override fun encode() = wrap(0x02, value.toByteArray())
        }

        object Null : Der() {
            override fun encode() = wrap(0x05, ByteArray(0))
        }

        class Utf8(private val text: String) : Der() {
            override fun encode() = wrap(0x0c, text.toByteArray(Charsets.UTF_8))
        }

        class BitString(private val bytes: ByteArray) : Der() {
            override fun encode() = wrap(0x03, byteArrayOf(0) + bytes)
        }

        /** 已经编好的 DER 片段，原样放进去。 */
        class Raw(private val bytes: ByteArray) : Der() {
            override fun encode() = bytes
        }

        class ObjectId(private val arcs: IntArray) : Der() {
            override fun encode(): ByteArray {
                val body = java.io.ByteArrayOutputStream()
                body.write(arcs[0] * 40 + arcs[1])
                for (arc in arcs.drop(2)) {
                    val groups = generateSequence(arc) { it ushr 7 }.takeWhile { it > 0 }.map { it and 0x7f }.toList().ifEmpty { listOf(0) }
                    groups.asReversed().forEachIndexed { i, g -> body.write(if (i < groups.size - 1) g or 0x80 else g) }
                }
                return wrap(0x06, body.toByteArray())
            }
        }

        /** 2050 年前按 UTCTime，之后按 GeneralizedTime（RFC 5280 4.1.2.5）。 */
        class Moment(at: ZonedDateTime) : Der() {
            private val utc = at.withZoneSameInstant(ZoneOffset.UTC)
            private val short = utc.year < 2050
            override fun encode() = wrap(
                if (short) 0x17 else 0x18,
                utc.format(DateTimeFormatter.ofPattern(if (short) "yyMMddHHmmss'Z'" else "yyyyMMddHHmmss'Z'")).toByteArray(Charsets.US_ASCII),
            )
        }
    }

    private fun lengthOf(n: Int): ByteArray = when {
        n < 0x80 -> byteArrayOf(n.toByte())
        else -> {
            val digits = generateSequence(n) { it ushr 8 }.takeWhile { it > 0 }.map { it.toByte() }.toList().asReversed()
            byteArrayOf((0x80 or digits.size).toByte()) + digits.toByteArray()
        }
    }
}
