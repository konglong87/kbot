package com.konglong.kbot.remote.server

import com.konglong.kbot.remote.net.WsCodec
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 一条已认证的 WebSocket 连接的发送端。 */
class WsConnection(val clientId: String, capacity: Int = 1024) {
    val outbox = Channel<ByteArray>(capacity)

    @Volatile var closed = false
        private set

    /** 要求关掉这条连接（写线程会发 close 帧再断开）。 */
    fun close(code: Int = WsCodec.CLOSE_NORMAL, reason: String = "") {
        if (closed) return
        closed = true
        outbox.trySend(WsCodec.encodeClose(code, reason))
        outbox.close()
    }
}

/** 所有在线的网页连接。事件泵往这里广播，撤销配对时按电脑断开。 */
class WsHub {
    private val lock = Any()
    private val conns = LinkedHashSet<WsConnection>()
    private val _count = MutableStateFlow(0)

    /** 在线的网页数量。 */
    val count: StateFlow<Int> = _count.asStateFlow()

    fun add(c: WsConnection) = synchronized(lock) {
        conns.add(c)
        _count.value = conns.size
    }

    fun remove(c: WsConnection) = synchronized(lock) {
        conns.remove(c)
        _count.value = conns.size
    }

    /** 同一条文字发给所有人。某条连接的缓冲满了（对方太慢），直接断开，让网页重连后重新拉数据。 */
    fun broadcast(text: String) {
        val frame = WsCodec.encodeText(text)
        val snapshot = synchronized(lock) { conns.toList() }
        for (c in snapshot) {
            if (c.closed) continue
            if (c.outbox.trySend(frame).isFailure) c.close(WsCodec.CLOSE_POLICY, "太慢了，请重连")
        }
    }

    fun disconnect(clientId: String) {
        val snapshot = synchronized(lock) { conns.filter { it.clientId == clientId } }
        snapshot.forEach { it.close(WsCodec.CLOSE_POLICY, "配对已被取消") }
    }

    fun closeAll() {
        val snapshot = synchronized(lock) { conns.toList() }
        snapshot.forEach { it.close(WsCodec.CLOSE_NORMAL, "服务已关闭") }
    }
}
