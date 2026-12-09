package com.konglong.kbot.shell.host

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

/**
 * 应用进程和 shell 身份的小进程之间的本地协议。每次调用一条短连接：
 * 请求 = 魔数 + 口令(UTF) + 操作码 + 参数；响应 = 状态字节（0 成功，1 失败）+ 内容（失败时是 UTF 错误信息）。
 * 口令只有应用进程和小进程知道，防止本机其他应用连上来乱发注入。
 */
object HostWire {
    const val MAGIC = 0x4b42_4f54 // "KBOT"
    const val OK = 0
    const val FAIL = 1

    const val OP_PING = 1
    const val OP_CREATE_DISPLAY = 2
    const val OP_RELEASE_DISPLAY = 3
    const val OP_TAP = 4
    const val OP_LONG_PRESS = 5
    const val OP_SWIPE = 6
    const val OP_KEY = 7
    const val OP_TEXT = 8
    const val OP_CAPTURE = 9
    const val OP_SCROLL = 10
    const val OP_SHUTDOWN = 11
    const val OP_DISPLAY_SIZE = 12

    const val SCROLL_UP = 0
    const val SCROLL_DOWN = 1
    const val SCROLL_LEFT = 2
    const val SCROLL_RIGHT = 3

    const val MAX_TEXT = 20_000

    class Request(val op: Int, val input: DataInputStream)

    fun writeRequest(out: DataOutputStream, token: String, op: Int, body: DataOutputStream.() -> Unit = {}) {
        out.writeInt(MAGIC)
        out.writeUTF(token)
        out.writeByte(op)
        out.body()
        out.flush()
    }

    /** 读请求头并校验；魔数或口令不对返回 null（调用方直接断开）。 */
    fun readRequest(input: DataInputStream, token: String): Request? {
        if (input.readInt() != MAGIC) return null
        val given = input.readUTF()
        if (!constantTimeEquals(given, token)) return null
        return Request(input.readUnsignedByte(), input)
    }

    fun writeOk(out: DataOutputStream, body: DataOutputStream.() -> Unit = {}) {
        out.writeByte(OK)
        out.body()
        out.flush()
    }

    fun writeFail(out: DataOutputStream, message: String) {
        out.writeByte(FAIL)
        out.writeUTF(message.take(2000))
        out.flush()
    }

    /** 读响应状态；失败时抛带原因的 [IOException]。 */
    fun readStatus(input: DataInputStream) {
        if (input.readUnsignedByte() != OK) throw IOException(input.readUTF())
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        val x = a.toByteArray()
        val y = b.toByteArray()
        var r = x.size xor y.size
        for (i in 0 until minOf(x.size, y.size)) r = r or (x[i].toInt() xor y[i].toInt())
        return r == 0
    }
}
