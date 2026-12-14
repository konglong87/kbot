package com.konglong.kbot.shell.adb

import com.konglong.kbot.shell.proto.PairingConstants
import com.konglong.kbot.shell.proto.PeerInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/** 用 6 位配对码向设备的配对服务注册我们的公钥。 */
class PairingClient(private val identity: AdbIdentity) {

    /** 成功返回；配对码错抛 [PairingException]（reason = WRONG_CODE）。 */
    suspend fun pair(host: String, port: Int, code: String) = withContext(Dispatchers.IO) {
        if (!LocalAddress.isLocal(host)) throw PairingException(PairingException.Reason.NETWORK, "配对服务不在本机，已忽略")
        val plain = Socket()
        try {
            plain.connect(InetSocketAddress(host, port), 8_000)
            plain.soTimeout = 15_000
            val ssl = AdbTlsClient(identity).upgrade(plain, host)
            try {
                ssl.startHandshake()
            } catch (e: IOException) {
                throw PairingException(PairingException.Reason.NETWORK, "TLS 握手失败: ${e.message}", e)
            }
            val exported = AdbTlsClient.exporterMaterial(ssl, PairingConstants.EXPORTER_LABEL, PairingConstants.EXPORTER_LENGTH)
            PairingExchange.runClient(
                ssl.inputStream, ssl.outputStream, exported, code,
                PeerInfo.forRsaKey(identity.publicKeyLine),
            )
        } catch (e: PairingException) {
            throw e
        } catch (e: IOException) {
            throw PairingException(PairingException.Reason.NETWORK, "连不上配对服务: ${e.message}", e)
        } finally {
            runCatching { plain.close() }
        }
    }
}
