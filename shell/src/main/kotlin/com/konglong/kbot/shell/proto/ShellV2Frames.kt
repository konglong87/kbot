package com.konglong.kbot.shell.proto

import java.io.ByteArrayOutputStream
import java.io.IOException

/** shell v2 服务在流上的分帧：1 字节通道号、4 字节小端长度、数据。 */
object ShellV2Frames {
    const val STDIN = 0
    const val STDOUT = 1
    const val STDERR = 2
    const val EXIT = 3
    const val CLOSE_STDIN = 4

    fun encode(channel: Int, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(5 + data.size)
        out.write(channel)
        for (i in 0 until 4) out.write(data.size ushr (8 * i))
        out.write(data)
        return out.toByteArray()
    }

    /** 流式切帧：数据可以按任意大小分批 [push]，凑齐的帧立刻交给 [sink]。 */
    class Splitter(private val sink: (channel: Int, data: ByteArray) -> Unit) {
        private val pending = ByteArrayOutputStream()

        fun push(chunk: ByteArray) {
            pending.write(chunk)
            var buf = pending.toByteArray()
            var pos = 0
            while (buf.size - pos >= 5) {
                var len = 0
                for (i in 4 downTo 1) len = (len shl 8) or (buf[pos + i].toInt() and 0xff)
                if (len < 0) throw IOException("shell v2 帧长度不对")
                if (buf.size - pos - 5 < len) break
                sink(buf[pos].toInt() and 0xff, buf.copyOfRange(pos + 5, pos + 5 + len))
                pos += 5 + len
            }
            pending.reset()
            pending.write(buf, pos, buf.size - pos)
        }
    }
}
