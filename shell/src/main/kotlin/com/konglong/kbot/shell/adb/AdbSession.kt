package com.konglong.kbot.shell.adb

import com.konglong.kbot.core.shell.ShellResult
import com.konglong.kbot.shell.proto.AdbFrame
import com.konglong.kbot.shell.proto.ShellV2Frames
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 已经握手完成的一条 adb 连接（TLS 之上，设备端 CNXN 已收到）。
 * 一个读协程负责收包并按流编号分发；多个流可以并发使用，写包用一把锁串起来。
 * 对每个流，一次只允许有一个未被对方确认的 WRTE（对方回 OKAY 才能发下一包）。
 */
class AdbSession(
    input: InputStream,
    private val output: OutputStream,
    val banner: String,
    peerVersion: Int,
    maxData: Int,
    scope: CoroutineScope,
    private val onClosed: (Throwable?) -> Unit = {},
) {
    /** CNXN 横幅里 `features=` 之后的功能列表。 */
    val features: Set<String> = banner.substringAfter("features=", "").substringBefore(';').split(',').filter { it.isNotEmpty() }.toSet()

    private val checksum = peerVersion < AdbFrame.FIRST_VERSION_WITHOUT_CHECKSUM
    private val chunkSize = maxData.coerceIn(4096, AdbFrame.MAX_DATA)
    private val streams = ConcurrentHashMap<Int, AdbStream>()
    private val nextId = AtomicInteger(1)
    private val writeLock = Mutex()
    private val closedFlag = AtomicBoolean(false)
    private val readJob: Job

    val isOpen: Boolean get() = !closedFlag.get()

    init {
        val din = DataInputStream(input)
        readJob = scope.launch(Dispatchers.IO) {
            var failure: Throwable? = null
            try {
                while (true) {
                    val p = AdbFrame.read(din, AdbFrame.MAX_DATA, checksum) ?: break
                    dispatch(p)
                }
            } catch (e: Throwable) {
                failure = e
            } finally {
                shutdown(failure)
            }
        }
    }

    private suspend fun dispatch(p: AdbFrame) {
        when (p.command) {
            AdbFrame.OKAY -> streams[p.arg1]?.onOkay(p.arg0)
            AdbFrame.WRTE -> {
                val s = streams[p.arg1] ?: return
                s.incoming.trySend(p.data)
                send(AdbFrame(AdbFrame.OKAY, s.localId, p.arg0))
            }
            AdbFrame.CLSE -> streams[p.arg1]?.onRemoteClose()
            else -> Unit // 连接建立后不会再有 CNXN/AUTH/STLS，忽略
        }
    }

    internal suspend fun send(p: AdbFrame) {
        withContext(Dispatchers.IO) {
            writeLock.withLock {
                try {
                    output.write(p.toBytes(checksum))
                    output.flush()
                } catch (e: IOException) {
                    shutdown(e)
                    throw e
                }
            }
        }
    }

    private fun shutdown(cause: Throwable?) {
        if (!closedFlag.compareAndSet(false, true)) return
        val err = IOException("adb 连接已断开" + (cause?.message?.let { ": $it" } ?: ""), cause)
        streams.values.toList().forEach { it.fail(err) }
        streams.clear()
        runCatching { output.close() }
        onClosed(cause)
    }

    fun close() {
        shutdown(null)
        readJob.cancel()
    }

    /** 打开一个服务流，如 `shell,v2,raw:id`。设备拒绝时抛 [IOException]。 */
    suspend fun open(service: String, timeoutMillis: Long = 10_000): AdbStream {
        if (!isOpen) throw IOException("adb 连接已断开")
        val id = nextId.getAndIncrement()
        val s = AdbStream(this, id)
        streams[id] = s
        try {
            send(AdbFrame(AdbFrame.OPEN, id, 0, (service + "\u0000").toByteArray(Charsets.UTF_8)))
            withTimeout(timeoutMillis) { s.opened.await() }
        } catch (e: Throwable) {
            streams.remove(id)
            if (e is TimeoutCancellationException) throw IOException("打开 $service 超时")
            throw e
        }
        return s
    }

    internal fun forget(id: Int) {
        streams.remove(id)
    }

    internal val maxChunk: Int get() = chunkSize

    /** 以 shell v2 协议跑一条命令，拿到分开的 stdout、stderr 和退出码。 */
    suspend fun exec(command: String, timeoutMillis: Long): ShellResult {
        val r = execRaw(command, timeoutMillis)
        return ShellResult(r.exitCode, r.stdout.toString(Charsets.UTF_8), r.stderr.toString(Charsets.UTF_8))
    }

    class RawResult(val exitCode: Int, val stdout: ByteArray, val stderr: ByteArray)

    /** 同 [exec]，但 stdout 保持原始字节（比如 screencap 输出的图片）。 */
    suspend fun execRaw(command: String, timeoutMillis: Long): RawResult {
        check("shell_v2" in features) { "设备不支持 shell v2" }
        val stream = open("shell,v2,raw:$command")
        val out = java.io.ByteArrayOutputStream()
        val err = java.io.ByteArrayOutputStream()
        var exit = -1
        val decoder = ShellV2Frames.Splitter { id, data ->
            when (id) {
                ShellV2Frames.STDOUT -> out.write(data)
                ShellV2Frames.STDERR -> err.write(data)
                ShellV2Frames.EXIT -> exit = data.firstOrNull()?.toInt()?.and(0xff) ?: 0
            }
        }
        try {
            withTimeout(timeoutMillis) {
                while (true) {
                    val chunk = stream.readOrNull() ?: break
                    decoder.push(chunk)
                }
            }
        } catch (e: TimeoutCancellationException) {
            throw IOException("命令超时(${timeoutMillis}ms): ${command.take(60)}")
        } finally {
            stream.close()
        }
        return RawResult(exit, out.toByteArray(), err.toByteArray())
    }
}

/** 一个 adb 流。读取用 [readOrNull]，写入用 [write]，用完 [close]。 */
class AdbStream internal constructor(private val session: AdbSession, internal val localId: Int) {
    internal val opened = CompletableDeferred<Unit>()
    internal val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    private val writePermit = Channel<Unit>(1)
    @Volatile private var remoteId = 0
    private val closed = AtomicBoolean(false)

    internal fun onOkay(remote: Int) {
        if (!opened.isCompleted) {
            remoteId = remote
            opened.complete(Unit)
        }
        writePermit.trySend(Unit)
    }

    internal fun onRemoteClose() {
        if (!opened.isCompleted) opened.completeExceptionally(IOException("设备拒绝了这个服务"))
        closed.set(true)
        incoming.close()
        writePermit.close()
        session.forget(localId)
    }

    internal fun fail(e: IOException) {
        opened.completeExceptionally(e)
        closed.set(true)
        incoming.close(e)
        writePermit.close(e)
    }

    /** 读下一块数据；流结束返回 null，连接断了抛 [IOException]。 */
    suspend fun readOrNull(): ByteArray? = try {
        incoming.receive()
    } catch (_: ClosedReceiveChannelException) {
        null
    }

    suspend fun write(data: ByteArray) {
        var pos = 0
        while (pos < data.size) {
            if (closed.get()) throw IOException("流已关闭")
            try {
                writePermit.receive()
            } catch (_: ClosedReceiveChannelException) {
                throw IOException("流已关闭")
            }
            val n = minOf(session.maxChunk, data.size - pos)
            session.send(AdbFrame(AdbFrame.WRTE, localId, remoteId, data.copyOfRange(pos, pos + n)))
            pos += n
        }
    }

    suspend fun close() {
        if (!closed.compareAndSet(false, true)) return
        incoming.close()
        writePermit.close()
        session.forget(localId)
        if (session.isOpen) runCatching { session.send(AdbFrame(AdbFrame.CLSE, localId, remoteId)) }
    }
}
