package com.konglong.kbot.shell.host

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class HostWireTest {
    private fun request(token: String, op: Int, body: DataOutputStream.() -> Unit = {}): DataInputStream {
        val b = ByteArrayOutputStream()
        HostWire.writeRequest(DataOutputStream(b), token, op, body)
        return DataInputStream(ByteArrayInputStream(b.toByteArray()))
    }

    @Test fun `口令对时能读出操作码和参数`() {
        val r = HostWire.readRequest(request("secret", HostWire.OP_TAP) { writeInt(3); writeInt(10); writeInt(20) }, "secret")
        assertNotNull(r)
        assertEquals(HostWire.OP_TAP, r.op)
        assertEquals(listOf(3, 10, 20), List(3) { r.input.readInt() })
    }

    @Test fun `口令不对或魔数不对返回 null`() {
        assertNull(HostWire.readRequest(request("wrong", HostWire.OP_PING), "secret"))
        assertNull(HostWire.readRequest(DataInputStream(ByteArrayInputStream(ByteArray(64))), "secret"))
    }

    @Test fun `响应成功带内容，失败带原因`() {
        val ok = ByteArrayOutputStream()
        HostWire.writeOk(DataOutputStream(ok)) { writeInt(42) }
        val okIn = DataInputStream(ByteArrayInputStream(ok.toByteArray()))
        HostWire.readStatus(okIn)
        assertEquals(42, okIn.readInt())

        val bad = ByteArrayOutputStream()
        HostWire.writeFail(DataOutputStream(bad), "虚拟屏建不出来")
        val e = assertFailsWith<IOException> { HostWire.readStatus(DataInputStream(ByteArrayInputStream(bad.toByteArray()))) }
        assertEquals("虚拟屏建不出来", e.message)
    }
}
