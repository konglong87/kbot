package com.konglong.kbot.shell.display

import android.content.Context
import com.konglong.kbot.shell.adb.ShellController
import com.konglong.kbot.shell.host.HostWire
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom

/**
 * 管理 shell 身份的常驻小进程（见 [com.konglong.kbot.shell.host.DisplayHostMain]）：
 * 没起就通过无线调试的 shell 把它拉起来，之后每次调用开一条本机短连接。
 * 端口和口令存在应用私有目录（开机次数变了就作废），应用重启后能接回还在跑的小进程；每次连接先双向认证；版本戳变了（应用升级）就让旧的退出再重起。
 */
internal class HostClient(private val context: Context, private val shell: ShellController) {
    private val startLock = Mutex()
    private val store = HostStateStore(File(File(context.filesDir, "kbot_shell").apply { mkdirs() }, "host")) {
        android.provider.Settings.Global.getInt(context.contentResolver, "boot_count", -1)
    }

    @Volatile private var port = 0
    @Volatile private var token = ""

    init {
        store.load()?.let { port = it.port; token = it.token }
    }

    /** 保证小进程在跑且版本对；失败抛 [IllegalStateException]。 */
    suspend fun ensureRunning() = startLock.withLock {
        val stamp = currentStamp()
        val running = if (port > 0) pingStamp() else null
        if (running == stamp) return@withLock
        if (running != null) {
            runCatching { rawCall(HostWire.OP_SHUTDOWN) { } }
            delay(500)
        }
        launch(stamp)
    }

    private suspend fun launch(stamp: String) {
        var lastLog = ""
        repeat(3) {
            val p = 20_000 + SecureRandom().nextInt(40_000)
            val t = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
            val apk = context.applicationInfo.sourceDir
            val cmd = "CLASSPATH='$apk' nohup setsid app_process /system/bin ${HOST_CLASS} $p $t '$stamp' " +
                "</dev/null >$LOG_FILE 2>&1 &"
            shell.exec(cmd, 10_000)
            port = p; token = t
            store.save(p, t)
            repeat(30) {
                delay(250)
                if (pingStamp() == stamp) return
            }
            lastLog = runCatching { shell.exec("cat $LOG_FILE", 5_000).stdout.trim() }.getOrDefault("")
        }
        throw IllegalStateException("后台虚拟屏进程没有起来" + if (lastLog.isNotEmpty()) "：$lastLog" else "")
    }

    private suspend fun pingStamp(): String? = try {
        rawCall(HostWire.OP_PING, {}) { readUTF() }
    } catch (_: IOException) {
        null
    }

    private fun currentStamp(): String {
        val pi = context.packageManager.getPackageInfo(context.packageName, 0)
        return "${pi.lastUpdateTime}-$PROTOCOL"
    }

    /** 调用小进程；连不上时重新拉起一次再试。 */
    suspend fun <T> call(op: Int, body: DataOutputStream.() -> Unit = {}, parse: DataInputStream.() -> T): T {
        try {
            return rawCall(op, body, parse)
        } catch (e: java.net.ConnectException) {
            ensureRunning()
            return rawCall(op, body, parse)
        } catch (e: HostWire.AuthException) {
            // 端口上的不是我们起的进程：不回退，直接换端口和口令重新拉起
            ensureRunning()
            return rawCall(op, body, parse)
        }
    }

    private suspend fun <T> rawCall(op: Int, body: DataOutputStream.() -> Unit = {}, parse: DataInputStream.() -> T): T =
        withContext(Dispatchers.IO) {
            val s = Socket()
            try {
                s.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 2_000)
                s.soTimeout = 5_000
                val out = DataOutputStream(s.getOutputStream().buffered())
                val input = DataInputStream(s.getInputStream().buffered())
                HostWire.clientHandshake(input, out, token)
                s.soTimeout = 30_000
                HostWire.writeRequest(out, op, body)
                HostWire.readStatus(input)
                input.parse()
            } finally {
                runCatching { s.close() }
            }
        }

    private companion object {
        const val HOST_CLASS = "com.konglong.kbot.shell.host.DisplayHostMain"
        const val LOG_FILE = "/data/local/tmp/kbot-host.log"
        const val PROTOCOL = 2
    }
}
