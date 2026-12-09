package com.konglong.kbot.shell.adb

import com.konglong.kbot.shell.proto.AdbFrame
import com.konglong.kbot.shell.proto.ShellV2Frames
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.io.DataInputStream
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 用一个假的 adbd（本机回环 socket）测多路复用、分包、并发、断线。 */
class AdbSessionTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val server = ServerSocket(0)
    private val toClose = mutableListOf<Socket>()

    @AfterTest fun tearDown() {
        toClose.forEach { runCatching { it.close() } }
        server.close()
        scope.cancel()
    }

    /** 启动假设备：对每个 OPEN 调用 [handler]，handler 拿到 (写包函数, 服务名, 本地流 id)。 */
    private fun fakeDevice(
        banner: String = "device::ro.product.name=fake;features=shell_v2,cmd",
        maxData: Int = 4096,
        handler: (send: (AdbFrame) -> Unit, service: String, remote: Int, incomingData: () -> ByteArray?) -> Unit,
    ): AdbSession {
        val clientSocket = Socket("127.0.0.1", server.localPort)
        val dev = server.accept()
        toClose += clientSocket; toClose += dev
        thread(isDaemon = true) {
            val din = DataInputStream(dev.getInputStream())
            val out = dev.getOutputStream()
            val lock = Any()
            fun send(p: AdbFrame) = synchronized(lock) { out.write(p.toBytes(false)); out.flush() }
            val inbox = java.util.concurrent.ConcurrentHashMap<Int, java.util.concurrent.LinkedBlockingQueue<ByteArray>>()
            try {
                while (true) {
                    val p = AdbFrame.read(din) ?: break
                    when (p.command) {
                        AdbFrame.OPEN -> {
                            val service = String(p.data).trimEnd('\u0000')
                            val q = java.util.concurrent.LinkedBlockingQueue<ByteArray>()
                            inbox[p.arg0] = q
                            thread(isDaemon = true) { handler(::send, service, p.arg0) { q.poll(2, java.util.concurrent.TimeUnit.SECONDS) } }
                        }
                        AdbFrame.WRTE -> {
                            inbox[p.arg0]?.put(p.data)
                            send(AdbFrame(AdbFrame.OKAY, 100 + p.arg0, p.arg0))
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
        return AdbSession(clientSocket.getInputStream(), clientSocket.getOutputStream(), banner, AdbFrame.VERSION, maxData, scope)
    }

    private fun accept(send: (AdbFrame) -> Unit, remote: Int) = send(AdbFrame(AdbFrame.OKAY, 100 + remote, remote))
    private fun reply(send: (AdbFrame) -> Unit, remote: Int, data: ByteArray) {
        send(AdbFrame(AdbFrame.WRTE, 100 + remote, remote, data))
    }
    private fun closeStream(send: (AdbFrame) -> Unit, remote: Int) = send(AdbFrame(AdbFrame.CLSE, 100 + remote, remote))

    @Test fun `exec 拿到 stdout、stderr 和退出码`() = runBlocking {
        val s = fakeDevice { send, service, remote, _ ->
            assertEquals("shell,v2,raw:id", service)
            accept(send, remote)
            reply(send, remote, ShellV2Frames.encode(ShellV2Frames.STDOUT, "uid=2000(shell)\n".toByteArray()))
            reply(send, remote, ShellV2Frames.encode(ShellV2Frames.STDERR, "warn".toByteArray()))
            reply(send, remote, ShellV2Frames.encode(ShellV2Frames.EXIT, byteArrayOf(3)))
            closeStream(send, remote)
        }
        val r = s.exec("id", 5000)
        assertEquals(3, r.exitCode)
        assertEquals("uid=2000(shell)\n", r.stdout)
        assertEquals("warn", r.stderr)
        assertTrue(s.features.contains("shell_v2"))
    }

    @Test fun `多条命令并发互不串话`() = runBlocking {
        val s = fakeDevice { send, service, remote, _ ->
            accept(send, remote)
            Thread.sleep((service.length * 7L) % 30)
            reply(send, remote, ShellV2Frames.encode(ShellV2Frames.STDOUT, service.toByteArray()))
            reply(send, remote, ShellV2Frames.encode(ShellV2Frames.EXIT, byteArrayOf(0)))
            closeStream(send, remote)
        }
        val results = (1..20).map { i -> async { s.exec("echo ${"x".repeat(i)}", 5000) } }.awaitAll()
        results.forEachIndexed { i, r -> assertEquals("shell,v2,raw:echo ${"x".repeat(i + 1)}", r.stdout) }
    }

    @Test fun `设备拒绝服务时 open 抛 IOException`() = runBlocking {
        val s = fakeDevice { send, _, remote, _ -> closeStream(send, remote) }
        assertFailsWith<IOException> { s.open("nope:") }
        Unit
    }

    @Test fun `写入超过 maxData 时自动分包，每包等对方确认`() = runBlocking {
        val received = java.util.concurrent.LinkedBlockingQueue<Int>()
        val s = fakeDevice(maxData = 4096) { send, _, remote, incoming ->
            accept(send, remote)
            var total = 0
            while (total < 10_000) {
                val d = incoming() ?: break
                received.put(d.size)
                total += d.size
            }
            closeStream(send, remote)
        }
        val stream = s.open("sink:")
        stream.write(ByteArray(10_000))
        val sizes = generateSequence { received.poll(2, java.util.concurrent.TimeUnit.SECONDS) }.take(3).toList()
        assertEquals(listOf(4096, 4096, 1808), sizes)
        assertEquals(null, stream.readOrNull())
    }

    @Test fun `命令超时抛异常并关闭流`() = runBlocking {
        val s = fakeDevice { send, _, remote, _ -> accept(send, remote) /* 之后一直不回 */ }
        assertFailsWith<IOException> { s.exec("sleep 100", 300) }
        Unit
    }

    @Test fun `设备断开后挂起的调用失败，会话标记为关闭`() = runBlocking {
        var closedCause: Throwable? = null
        val clientSocket = Socket("127.0.0.1", server.localPort)
        val dev = server.accept()
        val s = AdbSession(clientSocket.getInputStream(), clientSocket.getOutputStream(), "device::features=shell_v2", AdbFrame.VERSION, 4096, scope) { closedCause = it }
        val pending = async { runCatching { s.exec("sleep 100", 10_000) } }
        Thread.sleep(200)
        dev.close()
        assertTrue(pending.await().isFailure)
        assertFalse(s.isOpen)
        assertFailsWith<IOException> { s.exec("id", 1000) }
        clientSocket.close()
        Unit
    }
}
