package com.konglong.kbot.shell.adb

import com.konglong.kbot.shell.proto.AdbFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLException

class AdbConnectException(val reason: Reason, message: String, cause: Throwable? = null) : IOException(message, cause) {
    enum class Reason {
        /** 连不上端口：无线调试没开或端口变了。 */
        UNREACHABLE,
        /** 设备不认识我们的公钥：配对记录被撤销了。 */
        NOT_AUTHORIZED,
        PROTOCOL,
        /** 目标不是本机地址：只允许连本机的 adbd。 */
        NOT_LOCAL,
    }
}

/** 连 adbd：CNXN → 设备回 STLS → 回 STLS 并以配对过的证书做 TLS 1.3 → 设备在 TLS 上发 CNXN。 */
class AdbConnector(private val identity: AdbIdentity) {

    suspend fun connect(host: String, port: Int, scope: CoroutineScope, onClosed: (Throwable?) -> Unit): AdbSession =
        withContext(Dispatchers.IO) {
            if (!LocalAddress.isLocal(host)) throw AdbConnectException(AdbConnectException.Reason.NOT_LOCAL, "不连接非本机地址")
            val plain = Socket()
            try {
                try {
                    plain.connect(InetSocketAddress(host, port), 5_000)
                } catch (e: IOException) {
                    throw AdbConnectException(AdbConnectException.Reason.UNREACHABLE, "连不上 $host:$port", e)
                }
                plain.tcpNoDelay = true
                plain.soTimeout = 10_000
                val out = plain.getOutputStream()
                out.write(AdbFrame(AdbFrame.CNXN, AdbFrame.VERSION, AdbFrame.MAX_DATA, HOST_BANNER).toBytes(false))
                out.flush()
                val first = AdbFrame.read(DataInputStream(plain.getInputStream()))
                    ?: throw AdbConnectException(AdbConnectException.Reason.PROTOCOL, "设备没有回应")
                val session = when (first.command) {
                    AdbFrame.STLS -> upgrade(plain, host, scope, onClosed)
                    AdbFrame.CNXN -> throw AdbConnectException(AdbConnectException.Reason.PROTOCOL, "设备没有要求 TLS，不是无线调试端口")
                    else -> throw AdbConnectException(AdbConnectException.Reason.PROTOCOL, "意外的握手包 ${first}")
                }
                session
            } catch (e: Throwable) {
                runCatching { plain.close() }
                throw e
            }
        }

    private fun upgrade(plain: Socket, host: String, scope: CoroutineScope, onClosed: (Throwable?) -> Unit): AdbSession {
        plain.getOutputStream().apply {
            write(AdbFrame(AdbFrame.STLS, AdbFrame.STLS_VERSION, 0).toBytes(false))
            flush()
        }
        val ssl = AdbTlsClient(identity).upgrade(plain, host)
        val cnxn = try {
            ssl.startHandshake()
            // TLS 1.3 下客户端证书被拒会表现为读第一个包时收到 alert
            AdbFrame.read(DataInputStream(ssl.inputStream))
        } catch (e: SSLException) {
            throw AdbConnectException(AdbConnectException.Reason.NOT_AUTHORIZED, "设备拒绝了这台手机的身份", e)
        } catch (e: IOException) {
            throw AdbConnectException(AdbConnectException.Reason.NOT_AUTHORIZED, "TLS 握手后连接中断: ${e.message}", e)
        } ?: throw AdbConnectException(AdbConnectException.Reason.NOT_AUTHORIZED, "TLS 握手后设备关闭了连接")
        if (cnxn.command != AdbFrame.CNXN) throw AdbConnectException(AdbConnectException.Reason.PROTOCOL, "TLS 之后期望 CNXN，收到 $cnxn")
        plain.soTimeout = 0
        val maxData = if (cnxn.arg1 in 1..AdbFrame.MAX_DATA) cnxn.arg1 else 4096
        val banner = String(cnxn.data, Charsets.UTF_8).trimEnd('\u0000')
        return AdbSession(ssl.inputStream, ssl.outputStream, banner, cnxn.arg0, maxData, scope, onClosed)
    }

    private companion object {
        val HOST_BANNER = "host::features=shell_v2,cmd,stat_v2,apex,fixed_push_mkdir\u0000".toByteArray()
    }
}
