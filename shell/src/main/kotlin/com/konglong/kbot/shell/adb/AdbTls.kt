package com.konglong.kbot.shell.adb

import org.conscrypt.Conscrypt
import java.net.Socket
import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * 到设备的 TLS 1.3 客户端。TLS 提供方用应用自带的 Conscrypt（系统那份不开放导出密钥材料的接口）。
 * 设备的证书是临时自签的，不校验；可信关系来自配对码和设备对我们公钥的记忆。
 * 设备要客户端证书时出示 [identity] 里的那张。
 */
internal class AdbTlsClient(private val identity: AdbIdentity) {

    private val context: SSLContext by lazy {
        // 把身份放进一个内存里的密钥库，交给标准的密钥管理器去选
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
        store.setKeyEntry("device", identity.keyPair.private, NO_PASSWORD, arrayOf(identity.certificate))
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, NO_PASSWORD) }
        SSLContext.getInstance("TLSv1.3", Conscrypt.newProvider()).apply { init(keys.keyManagers, arrayOf(AcceptAnyPeer), null) }
    }

    /** 在已连通的 [plain] 之上套 TLS，握手由调用方触发。 */
    fun upgrade(plain: Socket, serverName: String): SSLSocket =
        (context.socketFactory.createSocket(plain, serverName, plain.port, true) as SSLSocket).also {
            it.enabledProtocols = arrayOf("TLSv1.3")
        }

    companion object {
        private val NO_PASSWORD = CharArray(0)

        /** RFC 5705 / 8446 的密钥材料导出，握手完成后才能调用。 */
        fun exporterMaterial(tls: SSLSocket, label: String, length: Int): ByteArray =
            Conscrypt.exportKeyingMaterial(tls, label, null, length) ?: error("TLS 会话没有给出导出密钥材料")
    }
}

private object AcceptAnyPeer : X509TrustManager {
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
}
