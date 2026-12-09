package com.konglong.kbot.shell.proto

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class AdbFrameTest {
    private fun parse(bytes: ByteArray, verify: Boolean = false) =
        AdbFrame.read(DataInputStream(ByteArrayInputStream(bytes)), verifyChecksum = verify)

    @Test fun `头部按小端排列，魔数是命令取反`() {
        val bytes = AdbFrame(AdbFrame.OKAY, 0x01020304, -1, byteArrayOf(7, 8)).toBytes(withChecksum = true)
        assertEquals(26, bytes.size)
        assertEquals("OKAY", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals(listOf<Byte>(4, 3, 2, 1), bytes.slice(4..7))
        assertEquals(listOf<Byte>(-1, -1, -1, -1), bytes.slice(8..11))
        assertEquals(listOf<Byte>(2, 0, 0, 0), bytes.slice(12..15))
        assertEquals(listOf<Byte>(15, 0, 0, 0), bytes.slice(16..19)) // 7 + 8
        assertEquals(AdbFrame.OKAY.inv(), (0 until 4).fold(0) { acc, i -> acc or ((bytes[20 + i].toInt() and 0xff) shl (8 * i)) })
    }

    @Test fun `编码后能原样读回`() {
        val data = ByteArray(5000) { (it * 31).toByte() }
        val back = parse(AdbFrame(AdbFrame.WRTE, 11, 22, data).toBytes(true), verify = true)!!
        assertEquals(AdbFrame.WRTE, back.command)
        assertEquals(11, back.arg0)
        assertEquals(22, back.arg1)
        assertContentEquals(data, back.data)
    }

    @Test fun `不带校验和时字段为 0，核对时才会失败`() {
        val bytes = AdbFrame(AdbFrame.WRTE, 1, 2, byteArrayOf(1, 2, 3)).toBytes(withChecksum = false)
        assertEquals(3, parse(bytes)!!.data.size)
        assertFailsWith<IOException> { parse(bytes, verify = true) }
    }

    @Test fun `校验和按无符号字节求和`() {
        assertEquals(300, AdbFrame.sumOf(byteArrayOf(-1, 44, 1)))
    }

    @Test fun `坏帧被拒绝，空流是 null`() {
        val ok = AdbFrame(AdbFrame.CLSE, 1, 2).toBytes(false)
        assertNull(parse(ByteArray(0)))
        assertFailsWith<IOException> { parse(ok.copyOf(10)) }
        assertFailsWith<IOException> { parse(ok.copyOf().also { it[23] = 0 }) }
        val big = AdbFrame(AdbFrame.WRTE, 1, 2, ByteArray(10)).toBytes(false)
        assertFailsWith<IOException> { AdbFrame.read(DataInputStream(ByteArrayInputStream(big)), maxData = 9) }
    }

    @Test fun `命令名可读`() {
        assertEquals("CNXN", AdbFrame.nameOf(AdbFrame.CNXN))
        assertEquals("STLS", AdbFrame.nameOf(AdbFrame.STLS))
        assertEquals("0x00000001", AdbFrame.nameOf(1))
    }
}

class ShellV2FramesTest {
    @Test fun `帧布局：通道号、小端长度、数据`() {
        assertEquals(listOf<Byte>(1, 3, 0, 0, 0, 65, 66, 67), ShellV2Frames.encode(ShellV2Frames.STDOUT, "ABC".toByteArray()).toList())
    }

    @Test fun `任意切分的输入都能还原出同样的帧`() {
        val stream = ShellV2Frames.encode(1, "hello".toByteArray()) + ShellV2Frames.encode(2, ByteArray(0)) + ShellV2Frames.encode(3, byteArrayOf(7))
        for (step in listOf(1, 2, 4, 9, stream.size)) {
            val seen = mutableListOf<Pair<Int, List<Byte>>>()
            val splitter = ShellV2Frames.Splitter { ch, d -> seen += ch to d.toList() }
            stream.toList().chunked(step).forEach { splitter.push(it.toByteArray()) }
            assertEquals(listOf(1 to "hello".toByteArray().toList(), 2 to emptyList(), 3 to listOf<Byte>(7)), seen, "step=$step")
        }
    }
}
