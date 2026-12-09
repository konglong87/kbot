package com.konglong.kbot.shell.proto

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException

/**
 * adb 传输层的一帧（见 adb 源码里的 protocol.txt）：六个小端 32 位整数组成的 24 字节头——
 * 命令、两个参数、数据长度、数据校验和、命令的按位取反——后面跟数据。
 */
class AdbFrame(val command: Int, val arg0: Int, val arg1: Int, val data: ByteArray = ByteArray(0)) {

    /** [withChecksum] 为 false 时校验和字段写 0（协议版本 ≥ 0x01000001 的对端不再检查）。 */
    fun toBytes(withChecksum: Boolean): ByteArray {
        val checksum = if (withChecksum) sumOf(data) else 0
        val out = ByteArray(HEADER_BYTES + data.size)
        listOf(command, arg0, arg1, data.size, checksum, command.inv()).forEachIndexed { slot, word -> putWord(out, slot, word) }
        System.arraycopy(data, 0, out, HEADER_BYTES, data.size)
        return out
    }

    override fun toString() = "${nameOf(command)}($arg0, $arg1, ${data.size}B)"

    private class Header(val command: Int, val arg0: Int, val arg1: Int, val size: Int, val checksum: Int, val magic: Int) {
        companion object {
            fun parse(raw: ByteArray) = raw.let { Header(word(it, 0), word(it, 1), word(it, 2), word(it, 3), word(it, 4), word(it, 5)) }
        }
    }

    companion object {
        const val HEADER_BYTES = 24

        /** 命令字就是四个 ASCII 字母按小端拼成的整数。 */
        private fun tag(name: String): Int = name.foldRight(0) { c, acc -> (acc shl 8) or c.code }

        val CNXN = tag("CNXN")
        val AUTH = tag("AUTH")
        val OPEN = tag("OPEN")
        val OKAY = tag("OKAY")
        val CLSE = tag("CLSE")
        val WRTE = tag("WRTE")
        val STLS = tag("STLS")

        const val VERSION = 0x01000001
        /** 对端协议版本不低于这个值时，不必核对数据校验和。 */
        const val FIRST_VERSION_WITHOUT_CHECKSUM = 0x01000001
        const val STLS_VERSION = 0x01000000
        const val MAX_DATA = 1 shl 20

        fun sumOf(bytes: ByteArray): Int = bytes.fold(0) { acc, b -> acc + (b.toInt() and 0xff) }

        fun nameOf(command: Int): String {
            val letters = (0 until 4).map { ((command ushr (8 * it)) and 0xff).toChar() }
            return if (letters.all { it in 'A'..'Z' }) letters.joinToString("") else "0x%08x".format(command)
        }

        /** 读一帧；流在帧边界处结束时返回 null，帧内中断或格式不对抛 [IOException]。 */
        fun read(input: DataInputStream, maxData: Int = MAX_DATA, verifyChecksum: Boolean = false): AdbFrame? {
            val raw = ByteArray(HEADER_BYTES)
            val first = input.read()
            if (first < 0) return null
            raw[0] = first.toByte()
            try {
                input.readFully(raw, 1, HEADER_BYTES - 1)
            } catch (e: EOFException) {
                throw IOException("adb 帧头不完整", e)
            }
            val h = Header.parse(raw)
            if (h.magic != h.command.inv()) throw IOException("adb 帧头校验失败")
            if (h.size !in 0..maxData) throw IOException("adb 帧数据过大: ${h.size}")
            val body = ByteArray(h.size).also { input.readFully(it) }
            if (verifyChecksum && h.checksum != sumOf(body)) throw IOException("adb 帧数据校验和不符")
            return AdbFrame(h.command, h.arg0, h.arg1, body)
        }

        private fun putWord(dst: ByteArray, slot: Int, v: Int) {
            for (i in 0 until 4) dst[slot * 4 + i] = (v ushr (8 * i)).toByte()
        }

        private fun word(src: ByteArray, slot: Int): Int =
            (0 until 4).fold(0) { acc, i -> acc or ((src[slot * 4 + i].toInt() and 0xff) shl (8 * i)) }
    }
}
