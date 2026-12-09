package com.konglong.kbot.shell.adb

import com.konglong.kbot.shell.proto.PeerInfo
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PairingExchangeTest {
    private val exported = ByteArray(64) { (it * 5).toByte() }
    private val clientInfo = PeerInfo.forRsaKey("client-key".toByteArray())
    private val serverInfo = PeerInfo.forRsaKey("server-key".toByteArray())

    private fun <T> withServer(serverCode: String, block: (Socket) -> T): Pair<T?, Result<ByteArray>> {
        ServerSocket(0).use { ss ->
            val pool = Executors.newSingleThreadExecutor()
            val serverResult = pool.submit<Result<ByteArray>> {
                ss.accept().use { s ->
                    runCatching { PairingExchange.runServer(s.getInputStream(), s.getOutputStream(), exported, serverCode, serverInfo) }
                }
            }
            val r = Socket("127.0.0.1", ss.localPort).use { block(it) }
            pool.shutdown()
            return r to serverResult.get()
        }
    }

    @Test fun `配对码一致时双方交换到对方的对端信息`() {
        val (got, server) = withServer("123456") { s ->
            PairingExchange.runClient(s.getInputStream(), s.getOutputStream(), exported, "123456", clientInfo)
        }
        assertContentEquals(serverInfo, got)
        assertContentEquals(clientInfo, server.getOrThrow())
    }

    @Test fun `配对码不一致时客户端得到 WRONG_CODE`() {
        val e = assertFailsWith<PairingException> {
            withServer("654321") { s ->
                PairingExchange.runClient(s.getInputStream(), s.getOutputStream(), exported, "123456", clientInfo)
            }
        }
        assertEquals(PairingException.Reason.WRONG_CODE, e.reason)
    }

    @Test fun `对端中途断开归为网络错误`() {
        ServerSocket(0).use { ss ->
            val t = Thread { ss.accept().close() }.apply { start() }
            val e = assertFailsWith<PairingException> {
                Socket("127.0.0.1", ss.localPort).use { PairingExchange.runClient(it.getInputStream(), it.getOutputStream(), exported, "1", clientInfo) }
            }
            assertEquals(PairingException.Reason.NETWORK, e.reason)
            t.join()
        }
    }
}
