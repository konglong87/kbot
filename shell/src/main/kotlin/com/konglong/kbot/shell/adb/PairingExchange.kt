package com.konglong.kbot.shell.adb

import com.konglong.kbot.shell.proto.PairingConstants
import com.konglong.kbot.shell.proto.PairingFrame
import com.konglong.kbot.shell.proto.PeerInfo
import com.konglong.kbot.shell.proto.SealedChannel
import com.konglong.kbot.shell.proto.Spake2
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException

class PairingException(val reason: Reason, message: String, cause: Throwable? = null) : IOException(message, cause) {
    enum class Reason { WRONG_CODE, PROTOCOL, NETWORK }
}

/**
 * 配对通道上的报文交换（TLS 已建好、密钥材料已导出之后）。只依赖字节流，所以能在电脑上和一个
 * 同样实现的服务端对跑。成功返回设备发来的对端信息（8192 字节）。
 */
object PairingExchange {

    fun runClient(input: InputStream, output: OutputStream, exporterOutput: ByteArray, code: String, ownInfo: ByteArray): ByteArray =
        converse(Spake2.Side.CLIENT, input, output, exporterOutput, code, ownInfo)

    /** 测试用的对端；设备上的配对服务端是系统自带的。 */
    internal fun runServer(input: InputStream, output: OutputStream, exporterOutput: ByteArray, code: String, ownInfo: ByteArray): ByteArray =
        converse(Spake2.Side.SERVER, input, output, exporterOutput, code, ownInfo)

    private fun converse(side: Spake2.Side, input: InputStream, output: OutputStream, exporterOutput: ByteArray, code: String, ownInfo: ByteArray): ByteArray {
        val din = DataInputStream(input)
        val asClient = side == Spake2.Side.CLIENT
        val handshake = Spake2.begin(
            side,
            ownName = if (asClient) PairingConstants.CLIENT_NAME else PairingConstants.SERVER_NAME,
            peerName = if (asClient) PairingConstants.SERVER_NAME else PairingConstants.CLIENT_NAME,
            password = PairingConstants.spakePassword(code, exporterOutput),
        )
        try {
            send(output, PairingFrame(PairingFrame.TYPE_SPAKE2, handshake.outbound))
            val secret = try {
                handshake.complete(receive(din, PairingFrame.TYPE_SPAKE2))
            } catch (e: IllegalArgumentException) {
                throw PairingException(PairingException.Reason.PROTOCOL, "设备发来的握手消息不合法", e)
            }
            val channel = SealedChannel(secret)
            send(output, PairingFrame(PairingFrame.TYPE_PEER_INFO, channel.seal(ownInfo)))
            val peerInfo = try {
                channel.open(receive(din, PairingFrame.TYPE_PEER_INFO))
            } catch (e: GeneralSecurityException) {
                throw PairingException(PairingException.Reason.WRONG_CODE, "配对码不对", e)
            }
            if (peerInfo.size != PeerInfo.TOTAL_BYTES) throw PairingException(PairingException.Reason.PROTOCOL, "设备的对端信息长度不对")
            return peerInfo
        } catch (e: PairingException) {
            throw e
        } catch (e: IOException) {
            // 配对码错时，设备往往在我们读到它的信息前就把连接关了
            throw PairingException(PairingException.Reason.NETWORK, "配对连接中断: ${e.message}", e)
        }
    }

    private fun send(output: OutputStream, frame: PairingFrame) {
        output.write(frame.toBytes())
        output.flush()
    }

    private fun receive(input: DataInputStream, expectedType: Int): ByteArray {
        val frame = PairingFrame.read(input)
        if (frame.type != expectedType) throw PairingException(PairingException.Reason.PROTOCOL, "配对帧类型不对: ${frame.type}")
        return frame.payload
    }
}
