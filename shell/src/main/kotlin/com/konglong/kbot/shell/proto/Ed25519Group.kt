package com.konglong.kbot.shell.proto

import java.math.BigInteger

/** 模 p = 2²⁵⁵ − 19 的域元素。值类只是给 BigInteger 套上「自动取模」的运算符。 */
@JvmInline
value class Fe private constructor(val value: BigInteger) {
    operator fun plus(o: Fe) = of(value + o.value)
    operator fun minus(o: Fe) = of(value - o.value)
    operator fun times(o: Fe) = of(value * o.value)
    operator fun unaryMinus() = of(value.negate())
    operator fun div(o: Fe) = this * o.inverse()
    fun inverse() = Fe(value.modInverse(MODULUS))
    fun power(e: BigInteger) = Fe(value.modPow(e, MODULUS))
    fun isOdd() = value.testBit(0)

    companion object {
        val MODULUS: BigInteger = BigInteger.ONE.shiftLeft(255) - BigInteger.valueOf(19)
        val ZERO = Fe(BigInteger.ZERO)
        val ONE = Fe(BigInteger.ONE)
        fun of(n: BigInteger) = Fe(n.mod(MODULUS))
        fun of(n: Long) = of(BigInteger.valueOf(n))
    }
}

/** edwards25519 上的仿射点。 */
data class CurvePoint(val x: Fe, val y: Fe)

/**
 * 曲线 −x² + y² = 1 + d·x²·y² 上握手要用的运算，公式取自 RFC 8032 第 5.1 节。
 * 用仿射坐标，加法公式对这条曲线是完备的（分母恒不为零）；标量乘用 4 位窗口。
 * 配对只在用户手动操作时做一次，所以不追求常数时间。
 */
object Ed25519Group {
    /** 基点所在素数阶子群的阶。 */
    val ORDER: BigInteger = BigInteger.ONE.shiftLeft(252) + BigInteger("27742317777372353535851937790883648493")

    private val D = Fe.of(-121665) / Fe.of(121666)
    private val I = Fe.of(2).power((Fe.MODULUS - BigInteger.ONE).shiftRight(2)) // √−1

    val IDENTITY = CurvePoint(Fe.ZERO, Fe.ONE)

    /** 基点 B：y = 4/5，x 取偶数那个根。 */
    val BASE: CurvePoint = requireNotNull(decompress(unhex("58" + "66".repeat(31))))

    fun add(a: CurvePoint, b: CurvePoint): CurvePoint {
        val product = D * a.x * b.x * a.y * b.y
        val xNumerator = a.x * b.y + a.y * b.x
        val yNumerator = a.y * b.y + a.x * b.x
        return CurvePoint(xNumerator / (Fe.ONE + product), yNumerator / (Fe.ONE - product))
    }

    fun negate(a: CurvePoint) = CurvePoint(-a.x, a.y)

    fun subtract(a: CurvePoint, b: CurvePoint) = add(a, negate(b))

    /** [k]·pt，k 可以超过 [ORDER]，按原值参与计算。 */
    fun multiply(pt: CurvePoint, k: BigInteger): CurvePoint {
        require(k.signum() >= 0) { "标量不能为负" }
        // multiples[i] = i·pt，i = 0..15
        val multiples = generateSequence(IDENTITY) { add(it, pt) }.take(16).toList()
        val windows = (k.bitLength() + 3) / 4
        return (windows - 1 downTo 0).fold(IDENTITY) { acc, w ->
            val shifted = (0 until 4).fold(acc) { p, _ -> add(p, p) }
            val digit = k.shiftRight(4 * w).toInt() and 15
            if (digit == 0) shifted else add(shifted, multiples[digit])
        }
    }

    /** 32 字节：y 按小端排，最高位存 x 的奇偶。 */
    fun compress(pt: CurvePoint): ByteArray {
        val out = leBytes(pt.y.value, 32)
        val signBit = if (pt.x.isOdd()) 0x80 else 0
        out[31] = (out[31].toInt() or signBit).toByte()
        return out
    }

    /** 还原压缩点；长度不对、y 越界或不在曲线上时返回 null。 */
    fun decompress(enc: ByteArray): CurvePoint? {
        if (enc.size != 32) return null
        val negative = enc[31] < 0
        val magnitude = enc.copyOf().also { it[31] = (it[31].toInt() and 0x7f).toByte() }
        val yInt = fromLe(magnitude)
        if (yInt >= Fe.MODULUS) return null
        val y = Fe.of(yInt)
        val x = recoverX(y) ?: return null
        if (x == Fe.ZERO && negative) return null
        return CurvePoint(if (x.isOdd() == negative) x else -x, y)
    }

    /** 解 x² = (y² − 1)/(d·y² + 1)：先试 (p+3)/8 次幂，不对再乘 √−1。无解返回 null。 */
    private fun recoverX(y: Fe): Fe? {
        val target = (y * y - Fe.ONE) / (D * y * y + Fe.ONE)
        val guess = target.power((Fe.MODULUS + BigInteger.valueOf(3)).shiftRight(3))
        return listOf(guess, guess * I).firstOrNull { it * it == target }
    }

    fun fromLe(bytes: ByteArray): BigInteger = BigInteger(1, bytes.reversedArray())

    fun leBytes(v: BigInteger, size: Int): ByteArray {
        val big = v.toByteArray().reversedArray()
        return big.copyOf(maxOf(size, big.size)).copyOf(size)
    }

    fun unhex(s: String): ByteArray = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
