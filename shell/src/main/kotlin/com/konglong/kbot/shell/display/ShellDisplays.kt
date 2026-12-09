package com.konglong.kbot.shell.display

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.konglong.kbot.core.screen.ActionOutcome
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.ScreenAction
import com.konglong.kbot.core.screen.ScreenActuator
import com.konglong.kbot.core.screen.ScreenCapturer
import com.konglong.kbot.core.screen.ScrollDirection
import com.konglong.kbot.core.screen.Screenshot
import com.konglong.kbot.core.screen.VirtualDisplayHandle
import com.konglong.kbot.core.screen.VirtualDisplayHost
import com.konglong.kbot.core.screen.VirtualDisplaySpec
import com.konglong.kbot.core.shell.ShellState
import com.konglong.kbot.shell.adb.ShellController
import com.konglong.kbot.shell.host.HostWire
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

private const val RECONNECT_WAIT_MILLIS = 10_000L

private fun DisplayTarget.id(): Int = when (this) {
    DisplayTarget.Main -> 0
    is DisplayTarget.Virtual -> displayId
}

/** 后台虚拟屏：建屏、释放在小进程里做，启动 App 走 shell 的 `am start --display`。 */
internal class ShellVirtualDisplays(
    private val shell: ShellController,
    private val host: HostClient,
) : VirtualDisplayHost {
    private val created = ConcurrentHashMap.newKeySet<Int>()

    /** 正在重连（比如应用刚被系统拉起）时最多等一会儿，别一上来就判不可用。 */
    override suspend fun isAvailable(): Boolean = when (shell.state.value) {
        is ShellState.Ready -> true
        is ShellState.NotPaired -> false
        else -> withTimeoutOrNull(RECONNECT_WAIT_MILLIS) { shell.state.first { it is ShellState.Ready } } != null
    }

    override suspend fun create(spec: VirtualDisplaySpec): VirtualDisplayHandle {
        shell.awaitSession()
        host.ensureRunning()
        val id = host.call(HostWire.OP_CREATE_DISPLAY, { writeUTF(spec.name); writeInt(spec.width); writeInt(spec.height); writeInt(spec.densityDpi) }) { readInt() }
        created += id
        return VirtualDisplayHandle(id, spec)
    }

    override suspend fun release(displayId: Int) {
        if (!created.remove(displayId)) return
        runCatching { host.call(HostWire.OP_RELEASE_DISPLAY, { writeInt(displayId) }) { } }
    }

    override suspend fun launchApp(displayId: Int, packageName: String): ActionOutcome {
        if (!PACKAGE_NAME.matches(packageName)) return ActionOutcome(false, "包名不合法: $packageName")
        return try {
            val component = resolveLauncher(packageName)
                ?: return ActionOutcome(false, "没有找到 $packageName 的启动入口，可能没安装")
            startOnDisplay(displayId, component)
        } catch (e: IllegalStateException) {
            ActionOutcome(false, e.message ?: "启动失败")
        }
    }

    /** 回桌面：虚拟屏上没有系统桌面按键，改成把桌面应用启动到这块屏上。 */
    suspend fun goHome(displayId: Int): ActionOutcome {
        val component = resolve("-c android.intent.category.HOME", "android.intent.action.MAIN")
            ?: return ActionOutcome(false, "没有找到桌面应用")
        return startOnDisplay(displayId, component)
    }

    private suspend fun startOnDisplay(displayId: Int, component: String): ActionOutcome {
        val r = shell.exec("am start --display $displayId -n $component", 15_000)
        val text = (r.stdout + r.stderr).trim()
        val failed = r.exitCode != 0 || text.contains("Error:") || text.contains("Exception")
        return if (failed) ActionOutcome(false, "启动失败: ${text.lineSequence().lastOrNull { it.isNotBlank() } ?: "未知错误"}")
        else ActionOutcome(true, if (text.contains("Warning:")) text.lineSequence().first { it.contains("Warning:") } else "")
    }

    private suspend fun resolveLauncher(pkg: String): String? =
        resolve("-c android.intent.category.LAUNCHER $pkg", "android.intent.action.MAIN")

    /** `cmd package resolve-activity --brief` 的最后一行是 `包名/类名`。 */
    private suspend fun resolve(args: String, action: String): String? {
        val r = shell.exec("cmd package resolve-activity --brief -a $action $args", 10_000)
        return r.stdout.lineSequence().map { it.trim() }.lastOrNull { COMPONENT.matches(it) }
    }

    private companion object {
        val PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")
        val COMPONENT = Regex("[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+")
    }
}

/** 往任意屏注入输入。控件 id 在 :shell 里解析不了，TapNode 会返回失败，由工具层改成坐标。 */
internal class ShellInputActuator(
    private val shell: ShellController,
    private val host: HostClient,
    private val displays: ShellVirtualDisplays,
) : ScreenActuator {

    override suspend fun perform(target: DisplayTarget, action: ScreenAction): ActionOutcome {
        val d = target.id()
        return try {
            if (action is ScreenAction.TapNode) return ActionOutcome(false, "shell 执行器不支持按控件 id 点击，请改用坐标点击")
            if (action is ScreenAction.LaunchApp) return displays.launchApp(d, action.packageName)
            if (action is ScreenAction.Home && d != 0) return displays.goHome(d)
            shell.awaitSession()
            host.ensureRunning()
            when (action) {
                is ScreenAction.Tap -> host.call(HostWire.OP_TAP, { writeInt(d); writeInt(action.x); writeInt(action.y) }) { }
                is ScreenAction.LongPress -> host.call(HostWire.OP_LONG_PRESS, { writeInt(d); writeInt(action.x); writeInt(action.y); writeLong(action.durationMillis) }) { }
                is ScreenAction.Swipe -> host.call(HostWire.OP_SWIPE, {
                    writeInt(d); writeInt(action.fromX); writeInt(action.fromY); writeInt(action.toX); writeInt(action.toY); writeLong(action.durationMillis)
                }) { }
                is ScreenAction.Scroll -> host.call(HostWire.OP_SCROLL, {
                    writeInt(d)
                    writeInt(when (action.direction) {
                        ScrollDirection.UP -> HostWire.SCROLL_UP
                        ScrollDirection.DOWN -> HostWire.SCROLL_DOWN
                        ScrollDirection.LEFT -> HostWire.SCROLL_LEFT
                        ScrollDirection.RIGHT -> HostWire.SCROLL_RIGHT
                    })
                }) { }
                ScreenAction.Back -> host.call(HostWire.OP_KEY, { writeInt(d); writeInt(KEYCODE_BACK) }) { }
                ScreenAction.Home -> host.call(HostWire.OP_KEY, { writeInt(d); writeInt(KEYCODE_HOME) }) { }
                is ScreenAction.InputText -> {
                    val bytes = action.text.toByteArray(Charsets.UTF_8)
                    host.call(HostWire.OP_TEXT, { writeInt(d); writeBoolean(action.replace); writeInt(bytes.size); write(bytes) }) { }
                }
                is ScreenAction.TapNode, is ScreenAction.LaunchApp -> error("unreachable")
            }
            ActionOutcome(true)
        } catch (e: Exception) {
            ActionOutcome(false, e.message ?: e::class.java.simpleName)
        }
    }

    private companion object {
        const val KEYCODE_HOME = 3
        const val KEYCODE_BACK = 4
    }
}

/** 虚拟屏从小进程取图，主屏用 screencap；都以 JPEG 返回。 */
internal class ShellScreenCapturer(
    private val shell: ShellController,
    private val host: HostClient,
) : ScreenCapturer {

    override suspend fun capture(target: DisplayTarget): Screenshot? = try {
        when (target) {
            DisplayTarget.Main -> captureMain()
            is DisplayTarget.Virtual -> {
                shell.awaitSession()
                host.ensureRunning()
                host.call(HostWire.OP_CAPTURE, { writeInt(target.displayId); writeInt(1) }) {
                    val w = readInt(); val h = readInt(); val n = readInt()
                    Screenshot("image/jpeg", ByteArray(n).also { readFully(it) }, w, h)
                }
            }
        }
    } catch (e: Exception) {
        null
    }

    private suspend fun captureMain(): Screenshot? {
        val r = shell.execRaw("screencap -p", 20_000)
        if (r.exitCode != 0 || r.stdout.isEmpty()) return null
        val bmp = BitmapFactory.decodeByteArray(r.stdout, 0, r.stdout.size) ?: return null
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
        val shot = Screenshot("image/jpeg", out.toByteArray(), bmp.width, bmp.height)
        bmp.recycle()
        return shot
    }
}
