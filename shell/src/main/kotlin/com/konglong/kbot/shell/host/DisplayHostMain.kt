package com.konglong.kbot.shell.host

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.system.exitProcess

/**
 * 以 shell 身份常驻的小进程，入口由 app_process 直接启动：
 * `CLASSPATH=<应用 apk> app_process /system/bin com.konglong.kbot.shell.host.DisplayHostMain <端口> <口令> <版本戳>`。
 * 它在 127.0.0.1 上监听，替应用做三件需要 shell 权限的事：建受信任的虚拟屏并持有它的 Surface、
 * 往任意屏注入触摸和按键、从虚拟屏的 Surface 取图。
 */
object DisplayHostMain {
    private const val STAMP_PROP = "kbot-host"

    @JvmStatic
    fun main(args: Array<String>) {
        if (args.size < 3) {
            System.err.println("用法: DisplayHostMain <端口> <口令> <版本戳>")
            exitProcess(2)
        }
        val port = args[0].toInt()
        val token = args[1]
        val stamp = args[2]
        Looper.prepareMainLooper()
        val host = HostServer(token, stamp)
        val server = try {
            ServerSocket(port, 16, InetAddress.getByName("127.0.0.1"))
        } catch (e: Exception) {
            System.err.println("$STAMP_PROP: 端口 $port 绑不上: ${e.message}")
            exitProcess(3)
        }
        Thread({ host.serve(server) }, "host-accept").apply { isDaemon = true }.start()
        Looper.loop()
    }
}

/** 虚拟屏和它的取图缓冲。 */
private class HostDisplay(
    val id: Int,
    val width: Int,
    val height: Int,
    val display: VirtualDisplay,
    val reader: ImageReader,
) {
    private var latest: Image? = null
    private val lock = Object()

    fun onImage(image: Image?) {
        synchronized(lock) {
            latest?.close()
            latest = image
            lock.notifyAll()
        }
    }

    /** 当前最新的一帧，必要时等一等；超时返回 null。调用方在回调里用完图像。 */
    fun <T> withFrame(waitMillis: Long, use: (Image) -> T): T? {
        synchronized(lock) {
            if (latest == null && waitMillis > 0) lock.wait(waitMillis)
            val img = latest ?: return null
            return use(img)
        }
    }

    fun release() {
        runCatching { display.release() }
        synchronized(lock) { latest?.close(); latest = null }
        runCatching { reader.close() }
    }
}

internal class HostServer(private val token: String, private val stamp: String) {
    private val displays = ConcurrentHashMap<Int, HostDisplay>()
    private val pool = Executors.newCachedThreadPool()
    private val imageThread = HandlerThread("host-images").apply { start() }
    private val imageHandler = Handler(imageThread.looper)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val displayManager: DisplayManager by lazy { HiddenApi.displayManager() }

    fun serve(server: ServerSocket) {
        while (true) {
            val s = server.accept()
            pool.execute { handle(s) }
        }
    }

    private fun handle(socket: Socket) {
        socket.use { s ->
            // 认证前只给很短的时间，免得没认证的连接长期占着线程
            s.soTimeout = 3_000
            val input = DataInputStream(s.getInputStream().buffered())
            val out = DataOutputStream(s.getOutputStream().buffered())
            try {
                val req = HostWire.readRequest(input, out, token) ?: return
                s.soTimeout = 30_000
                try {
                    dispatch(req, out)
                } catch (e: Throwable) {
                    val cause = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
                    HostWire.writeFail(out, "${cause::class.java.simpleName}: ${cause.message}")
                }
            } catch (_: java.io.IOException) {
            }
        }
    }

    private fun dispatch(req: HostWire.Request, out: DataOutputStream) {
        val i = req.input
        when (req.op) {
            HostWire.OP_PING -> HostWire.writeOk(out) { writeUTF(stamp) }
            HostWire.OP_CREATE_DISPLAY -> {
                val name = i.readUTF(); val w = i.readInt(); val h = i.readInt(); val dpi = i.readInt()
                val id = createDisplay(name, w, h, dpi)
                HostWire.writeOk(out) { writeInt(id) }
            }
            HostWire.OP_RELEASE_DISPLAY -> {
                val d = displays.remove(i.readInt())
                if (d != null) onMain { d.release() }
                HostWire.writeOk(out)
            }
            HostWire.OP_TAP -> { tap(i.readInt(), i.readInt(), i.readInt(), 0); HostWire.writeOk(out) }
            HostWire.OP_LONG_PRESS -> { tap(i.readInt(), i.readInt(), i.readInt(), i.readLong()); HostWire.writeOk(out) }
            HostWire.OP_SWIPE -> {
                swipe(i.readInt(), i.readInt(), i.readInt(), i.readInt(), i.readInt(), i.readLong())
                HostWire.writeOk(out)
            }
            HostWire.OP_KEY -> { HiddenApi.keyPress(i.readInt(), i.readInt()); HostWire.writeOk(out) }
            HostWire.OP_TEXT -> {
                val display = i.readInt(); val replace = i.readBoolean(); val len = i.readInt()
                require(len in 0..HostWire.MAX_TEXT) { "文字过长" }
                val text = String(ByteArray(len).also { i.readFully(it) }, Charsets.UTF_8)
                inputText(display, text, replace)
                HostWire.writeOk(out)
            }
            HostWire.OP_SCROLL -> { scroll(i.readInt(), i.readInt()); HostWire.writeOk(out) }
            HostWire.OP_DISPLAY_SIZE -> {
                val (w, h) = sizeOf(i.readInt())
                HostWire.writeOk(out) { writeInt(w); writeInt(h) }
            }
            HostWire.OP_CAPTURE -> capture(i.readInt(), i.readInt(), out)
            HostWire.OP_SHUTDOWN -> {
                HostWire.writeOk(out)
                displays.values.forEach { it.release() }
                Thread { Thread.sleep(200); exitProcess(0) }.start()
            }
            else -> HostWire.writeFail(out, "未知操作 ${req.op}")
        }
    }

    // ---- 虚拟屏 ----

    /** 系统的显示接口要在有 Looper 的线程上调用，统一切到主线程做。 */
    private fun <T> onMain(block: () -> T): T {
        val result = java.util.concurrent.atomic.AtomicReference<Result<T>>()
        val latch = java.util.concurrent.CountDownLatch(1)
        mainHandler.post {
            result.set(runCatching(block))
            latch.countDown()
        }
        check(latch.await(15, java.util.concurrent.TimeUnit.SECONDS)) { "系统显示服务没有响应" }
        return result.get().getOrThrow()
    }

    private fun createDisplay(name: String, w: Int, h: Int, dpi: Int): Int = onMain { createDisplayOnMain(name, w, h, dpi) }

    private fun createDisplayOnMain(name: String, w: Int, h: Int, dpi: Int): Int {
        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        val flags = FLAG_PUBLIC or FLAG_PRESENTATION or FLAG_OWN_CONTENT_ONLY or FLAG_SUPPORTS_TOUCH or
            FLAG_DESTROY_CONTENT_ON_REMOVAL or FLAG_TRUSTED or FLAG_OWN_DISPLAY_GROUP or FLAG_ALWAYS_UNLOCKED or FLAG_OWN_FOCUS
        val vd = displayManager.createVirtualDisplay(name, w, h, dpi, reader.surface, flags)
            ?: error("系统没有创建出虚拟屏")
        val d = HostDisplay(vd.display.displayId, w, h, vd, reader)
        reader.setOnImageAvailableListener({ r ->
            // 只保留最新一帧，旧的立即归还，避免队列堵住让系统停止出图
            d.onImage(runCatching { r.acquireLatestImage() }.getOrNull())
        }, imageHandler)
        displays[d.id] = d
        return d.id
    }

    private fun sizeOf(displayId: Int): Pair<Int, Int> {
        displays[displayId]?.let { return it.width to it.height }
        return onMain {
            val d = displayManager.getDisplay(displayId) ?: error("没有 displayId=$displayId 的屏")
            val p = android.graphics.Point()
            @Suppress("DEPRECATION") d.getRealSize(p)
            p.x to p.y
        }
    }

    // ---- 输入 ----

    private fun tap(display: Int, x: Int, y: Int, holdMillis: Long) {
        val down = android.os.SystemClock.uptimeMillis()
        HiddenApi.motion(down, MotionEvent.ACTION_DOWN, x.toFloat(), y.toFloat(), display)
        Thread.sleep(if (holdMillis > 0) holdMillis else 40)
        HiddenApi.motion(down, MotionEvent.ACTION_UP, x.toFloat(), y.toFloat(), display)
    }

    private fun swipe(display: Int, x1: Int, y1: Int, x2: Int, y2: Int, durationMillis: Long) {
        val down = android.os.SystemClock.uptimeMillis()
        val dur = durationMillis.coerceIn(50, 5_000)
        HiddenApi.motion(down, MotionEvent.ACTION_DOWN, x1.toFloat(), y1.toFloat(), display)
        val steps = (dur / 16).toInt().coerceAtLeast(2)
        for (s in 1..steps) {
            Thread.sleep(dur / steps)
            val f = s.toFloat() / steps
            HiddenApi.motion(down, MotionEvent.ACTION_MOVE, x1 + (x2 - x1) * f, y1 + (y2 - y1) * f, display)
        }
        HiddenApi.motion(down, MotionEvent.ACTION_UP, x2.toFloat(), y2.toFloat(), display)
    }

    /** 在屏中间沿一个方向滑一段；方向指的是内容移动的方向（向下滚 = 手指向上推）。 */
    private fun scroll(display: Int, direction: Int) {
        val (w, h) = sizeOf(display)
        val cx = w / 2; val cy = h / 2
        val dx = (w * 0.3).toInt(); val dy = (h * 0.3).toInt()
        when (direction) {
            HostWire.SCROLL_DOWN -> swipe(display, cx, cy + dy, cx, cy - dy, 350)
            HostWire.SCROLL_UP -> swipe(display, cx, cy - dy, cx, cy + dy, 350)
            HostWire.SCROLL_RIGHT -> swipe(display, cx + dx, cy, cx - dx, cy, 350)
            HostWire.SCROLL_LEFT -> swipe(display, cx - dx, cy, cx + dx, cy, 350)
            else -> error("未知滚动方向 $direction")
        }
    }

    /**
     * 输入文字：写剪贴板再发「粘贴」键，这样中文也行。[replace] 时先全选。
     * 写不了剪贴板且文字是键盘能直接打出的字符时，退回逐字按键。
     */
    private fun inputText(display: Int, text: String, replace: Boolean) {
        if (replace) HiddenApi.keyPress(display, KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
        if (text.isEmpty()) {
            if (replace) HiddenApi.keyPress(display, KeyEvent.KEYCODE_DEL)
            return
        }
        try {
            HiddenApi.setClipboardText(text)
            Thread.sleep(80)
            HiddenApi.keyPress(display, KeyEvent.KEYCODE_PASTE)
            Thread.sleep(150)
        } catch (e: Throwable) {
            if (!HiddenApi.typeAsKeys(display, text)) throw IllegalStateException("无法输入这段文字（剪贴板不可用，且含键盘打不出的字符）", e)
        } finally {
            HiddenApi.clearClipboard()
        }
    }

    // ---- 截图 ----

    /** 响应：宽、高、长度、图片字节。[format] 0 = PNG，其余 = JPEG。 */
    private fun capture(displayId: Int, format: Int, out: DataOutputStream) {
        val d = displays[displayId] ?: error("不是由这个小进程建的虚拟屏: $displayId")
        val bytes = d.withFrame(2_000) { img ->
            val plane = img.planes[0]
            val rowPixels = plane.rowStride / plane.pixelStride
            val full = Bitmap.createBitmap(rowPixels, d.height, Bitmap.Config.ARGB_8888)
            full.copyPixelsFromBuffer(plane.buffer)
            val bmp = if (rowPixels != d.width) Bitmap.createBitmap(full, 0, 0, d.width, d.height).also { full.recycle() } else full
            val baos = ByteArrayOutputStream()
            if (format == 0) bmp.compress(Bitmap.CompressFormat.PNG, 100, baos) else bmp.compress(Bitmap.CompressFormat.JPEG, 85, baos)
            bmp.recycle()
            baos.toByteArray()
        } ?: error("虚拟屏还没有画面")
        HostWire.writeOk(out) {
            writeInt(d.width); writeInt(d.height); writeInt(bytes.size); write(bytes)
        }
    }

    private companion object {
        // DisplayManager 里的虚拟屏标志位（部分是隐藏常量，按位值写死）
        const val FLAG_PUBLIC = 1 shl 0
        const val FLAG_PRESENTATION = 1 shl 1
        const val FLAG_OWN_CONTENT_ONLY = 1 shl 3
        const val FLAG_SUPPORTS_TOUCH = 1 shl 6
        const val FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        const val FLAG_TRUSTED = 1 shl 10
        const val FLAG_OWN_DISPLAY_GROUP = 1 shl 11
        const val FLAG_ALWAYS_UNLOCKED = 1 shl 12
        const val FLAG_OWN_FOCUS = 1 shl 14
    }
}
