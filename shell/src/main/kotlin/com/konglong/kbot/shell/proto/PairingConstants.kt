package com.konglong.kbot.shell.proto

/** 配对协议里写死的名字、标签和对端信息格式。 */
object PairingConstants {
    /** TLS 导出密钥材料用的标签（含结尾的 0）与长度。 */
    const val EXPORTER_LABEL = "adb-label\u0000"
    const val EXPORTER_LENGTH = 64

    val CLIENT_NAME: ByteArray = "adb pair client\u0000".toByteArray(Charsets.US_ASCII)
    val SERVER_NAME: ByteArray = "adb pair server\u0000".toByteArray(Charsets.US_ASCII)

    /** SPAKE2 的口令：配对码的字节后面接上 TLS 导出的密钥材料。 */
    fun spakePassword(pairingCode: String, exporterOutput: ByteArray): ByteArray =
        pairingCode.toByteArray(Charsets.UTF_8) + exporterOutput
}

/** 配对时双方互发的对端信息：一个类型字节加数据，总长固定 8192。 */
object PeerInfo {
    const val TYPE_RSA_PUBLIC_KEY = 0
    const val TOTAL_BYTES = 8192

    fun forRsaKey(keyLine: ByteArray): ByteArray {
        require(keyLine.size < TOTAL_BYTES) { "公钥行太长" }
        return ByteArray(TOTAL_BYTES).also {
            it[0] = TYPE_RSA_PUBLIC_KEY.toByte()
            keyLine.copyInto(it, 1)
        }
    }

    fun kindOf(info: ByteArray): Int {
        require(info.size == TOTAL_BYTES) { "对端信息长度不对: ${info.size}" }
        return info[0].toInt() and 0xff
    }
}
