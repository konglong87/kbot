package com.konglong.kbot.shell.host

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 应用进程和 shell 身份的小进程之间的本地协议。每次调用一条短连接，先双向认证再谈业务：
 *  1. 应用发魔数 + 随机数 Nc；
 *  2. 小进程回随机数 Ns + HMAC(口令, "S" ‖ Nc ‖ Ns)，证明自己知道口令；应用验证不过就断开，什么业务数据都不发；
 *  3. 应用回 HMAC(口令, "C" ‖ Ns ‖ Nc)，小进程验证不过就断开；
 *  4. 之后才是请求 = 操作码 + 参数；响应 = 状态字节（0 成功，1 失败）+ 内容（失败时是 UTF 错误信息）。
 * 口令只有应用进程和小进程知道，永远不出现在连接上，两个方向的标记不同，不能互相反射。
 */
object HostWire {
    const val MAGIC = 0x4b42_4f54 // "KBOT"
    const val OK = 0
    const val FAIL = 1
    const val NONCE_BYTES = 16
    private const val MAC_BYTES = 32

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

    /** 对端没能证明自己知道口令。 */
    class AuthException(message: String) : IOException(message)

    private val random = SecureRandom()

    private fun mac(token: String, tag: Char, first: ByteArray, second: ByteArray): ByteArray {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(token.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        m.update(tag.code.toByte())
        m.update(first)
        m.update(second)
        return m.doFinal()
    }

    private fun nonce() = ByteArray(NONCE_BYTES).also { random.nextBytes(it) }

    /** 应用一侧：认证小进程并向它证明自己。验证失败抛 [AuthException]，此前除了随机数没有发出任何东西。 */
    fun clientHandshake(input: DataInputStream, out: DataOutputStream, token: String) {
        val nc = nonce()
        try {
            out.writeInt(MAGIC)
            out.write(nc)
            out.flush()
            val ns = ByteArray(NONCE_BYTES).also { input.readFully(it) }
            val proof = ByteArray(MAC_BYTES).also { input.readFully(it) }
            if (!MessageDigest.isEqual(proof, mac(token, 'S', nc, ns))) throw AuthException("对端不是我们起的后台进程")
            out.write(mac(token, 'C', ns, nc))
            out.flush()
        } catch (e: AuthException) {
            throw e
        } catch (e: IOException) {
            // 对端不说我们的协议（旧版本或别的程序）：同样当作认证失败，上层会重新拉起
            throw AuthException("认证握手没有完成: ${e.message}")
        }
    }

    fun writeRequest(out: DataOutputStream, op: Int, body: DataOutputStream.() -> Unit = {}) {
        out.writeByte(op)
        out.body()
        out.flush()
    }

    /** 小进程一侧：认证应用并读请求头；魔数或证明不对返回 null（调用方直接断开）。 */
    fun readRequest(input: DataInputStream, out: DataOutputStream, token: String): Request? {
        if (input.readInt() != MAGIC) return null
        val nc = ByteArray(NONCE_BYTES).also { input.readFully(it) }
        val ns = nonce()
        out.write(ns)
        out.write(mac(token, 'S', nc, ns))
        out.flush()
        val proof = ByteArray(MAC_BYTES).also { input.readFully(it) }
        if (!MessageDigest.isEqual(proof, mac(token, 'C', ns, nc))) return null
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
}
