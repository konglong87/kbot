package com.konglong.kbot.shell.proto

import java.io.DataInputStream
import java.io.IOException
import java.nio.ByteBuffer

/**
 * 配对通道上的一帧：1 字节版本、1 字节类型、4 字节大端负载长度，后面是负载。
 */
class PairingFrame(val type: Int, val payload: ByteArray) {

    fun toBytes(): ByteArray =
        ByteBuffer.allocate(HEADER_BYTES + payload.size)
            .put(CURRENT_VERSION.toByte())
            .put(type.toByte())
            .putInt(payload.size)
            .put(payload)
            .array()

    companion object {
        const val CURRENT_VERSION = 1
        const val TYPE_SPAKE2 = 0
        const val TYPE_PEER_INFO = 1
        const val HEADER_BYTES = 6
        const val MAX_PAYLOAD = 16 * 1024

        /** 读一帧；头部不合法抛 [IOException]。 */
        fun read(input: DataInputStream): PairingFrame {
            val head = ByteArray(HEADER_BYTES)
            input.readFully(head)
            val buf = ByteBuffer.wrap(head)
            buf.get() // 版本：目前只有 1，不做限制
            val type = buf.get().toInt() and 0xff
            val size = buf.getInt()
            if (size < 0 || size > MAX_PAYLOAD) throw IOException("配对帧负载长度不合法: $size")
            return PairingFrame(type, ByteArray(size).also { input.readFully(it) })
        }
    }
}
