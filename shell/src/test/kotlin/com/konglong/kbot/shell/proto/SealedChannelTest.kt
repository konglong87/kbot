package com.konglong.kbot.shell.proto

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException
import java.security.GeneralSecurityException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SealedChannelTest {
    private val secret = ByteArray(64) { (it * 7).toByte() }

    @Test fun `按顺序收发，计数器对得上`() {
        val tx = SealedChannel(secret)
        val rx = SealedChannel(secret)
        val first = tx.seal("你好".toByteArray())
        val second = tx.seal("第二条".toByteArray())
        assertContentEquals("你好".toByteArray(), rx.open(first))
        assertContentEquals("第二条".toByteArray(), rx.open(second))
    }

    @Test fun `乱序、换钥匙、篡改都会失败`() {
        val tx = SealedChannel(secret)
        tx.seal(byteArrayOf(0))
        val late = tx.seal(byteArrayOf(1))
        assertFailsWith<GeneralSecurityException> { SealedChannel(secret).open(late) }
        assertFailsWith<GeneralSecurityException> { SealedChannel(ByteArray(64)).open(SealedChannel(secret).seal(byteArrayOf(1))) }
        val bent = SealedChannel(secret).seal(byteArrayOf(1, 2, 3))
        bent[1] = (bent[1].toInt() xor 0x40).toByte()
        assertFailsWith<GeneralSecurityException> { SealedChannel(secret).open(bent) }
    }

    @Test fun `密文比明文长 16 字节的标签`() {
        assertEquals(100 + 16, SealedChannel(secret).seal(ByteArray(100)).size)
    }
}

class PairingFrameTest {
    @Test fun `编码布局：版本、类型、大端长度、负载`() {
        val bytes = PairingFrame(PairingFrame.TYPE_PEER_INFO, ByteArray(300) { 9 }).toBytes()
        assertEquals(306, bytes.size)
        assertEquals(listOf<Byte>(1, 1, 0, 0, 1, 44), bytes.take(6))
    }

    @Test fun `读回来与写出去一致`() {
        val frame = PairingFrame(PairingFrame.TYPE_SPAKE2, byteArrayOf(5, 6, 7))
        val back = PairingFrame.read(DataInputStream(ByteArrayInputStream(frame.toBytes())))
        assertEquals(PairingFrame.TYPE_SPAKE2, back.type)
        assertContentEquals(byteArrayOf(5, 6, 7), back.payload)
    }

    @Test fun `长度超限或负数被拒绝`() {
        assertFailsWith<IOException> { PairingFrame.read(DataInputStream(ByteArrayInputStream(byteArrayOf(1, 0, 0, 1, 0, 0)))) }
        assertFailsWith<IOException> { PairingFrame.read(DataInputStream(ByteArrayInputStream(byteArrayOf(1, 0, -1, -1, -1, -1)))) }
    }
}

class PairingConstantsTest {
    @Test fun `口令是配对码字节接导出密钥`() {
        assertContentEquals(byteArrayOf('1'.code.toByte(), '2'.code.toByte(), 9, 8), PairingConstants.spakePassword("12", byteArrayOf(9, 8)))
    }

    @Test fun `对端信息固定 8192 字节，首字节是类型`() {
        val info = PeerInfo.forRsaKey("abc".toByteArray())
        assertEquals(8192, info.size)
        assertEquals(PeerInfo.TYPE_RSA_PUBLIC_KEY, PeerInfo.kindOf(info))
        assertEquals('a'.code.toByte(), info[1])
        assertFailsWith<IllegalArgumentException> { PeerInfo.kindOf(ByteArray(10)) }
    }

    @Test fun `标签和名字都以 0 结尾`() {
        assertEquals(10, PairingConstants.EXPORTER_LABEL.length)
        assertEquals(0.toByte(), PairingConstants.CLIENT_NAME.last())
        assertEquals(0.toByte(), PairingConstants.SERVER_NAME.last())
    }
}
