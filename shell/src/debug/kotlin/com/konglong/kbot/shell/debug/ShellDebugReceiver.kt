package com.konglong.kbot.shell.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.ScreenAction
import com.konglong.kbot.core.screen.VirtualDisplaySpec
import com.konglong.kbot.shell.ShellModule
import com.konglong.kbot.shell.adb.AdbEndpoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

/**
 * 调试广播（只在 debug 包里）。结果写 logcat 的 `KbotShellDebug` 标签，大块输出写到 files/debug/ 下。
 *
 * - `--es op pair --es host H --ei port P --es code C`
 * - `--es op connect --es host H --ei port P`   （不靠 mDNS 直连）
 * - `--es op exec --es cmd "id"`
 * - `--es op display --ei w 720 --ei h 1280`     建虚拟屏
 * - `--es op launch --ei display N --es pkg P`
 * - `--es op act --ei display N --es action tap --ei x 100 --ei y 200`（tap/swipe/back/home/text/scroll）
 * - `--es op shot --ei display N`
 * - `--es op release --ei display N`
 * - `--es op unpair`
 */
class ShellDebugReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val module = ShellModule.current ?: return log("ShellModule 还没启动")
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                log("结果: " + run(context, module, intent))
            } catch (e: Throwable) {
                log("失败: ${e::class.java.simpleName}: ${e.message}")
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun run(context: Context, module: ShellModule, i: Intent): String {
        val c = module.controller
        return when (val op = i.getStringExtra("op")) {
            "pair" -> { c.pair(i.getStringExtra("host") ?: "127.0.0.1", i.getIntExtra("port", 0), i.getStringExtra("code") ?: ""); "配对成功" }
            "connect" -> { c.manualConnect = AdbEndpoint("manual", i.getStringExtra("host") ?: "127.0.0.1", i.getIntExtra("port", 0)); c.reconnectNow(); "已指定端点" }
            "unpair" -> { c.unpair(); "已忘记配对" }
            "state" -> module.shell.state.value.toString()
            "exec" -> module.shell.exec(i.getStringExtra("cmd") ?: "id").toString()
            "display" -> module.virtualDisplays.create(VirtualDisplaySpec("debug", i.getIntExtra("w", 720), i.getIntExtra("h", 1280), i.getIntExtra("dpi", 320))).toString()
            "release" -> { module.virtualDisplays.release(i.getIntExtra("display", -1)); "已释放" }
            "launch" -> module.virtualDisplays.launchApp(i.getIntExtra("display", -1), i.getStringExtra("pkg") ?: "").toString()
            "act" -> {
                val target = i.getIntExtra("display", 0).let { if (it == 0) DisplayTarget.Main else DisplayTarget.Virtual(it) }
                val x = i.getIntExtra("x", 0); val y = i.getIntExtra("y", 0)
                val action = when (i.getStringExtra("action")) {
                    "tap" -> ScreenAction.Tap(x, y)
                    "long" -> ScreenAction.LongPress(x, y)
                    "swipe" -> ScreenAction.Swipe(x, y, i.getIntExtra("x2", x), i.getIntExtra("y2", y))
                    "back" -> ScreenAction.Back
                    "home" -> ScreenAction.Home
                    "text" -> ScreenAction.InputText(i.getStringExtra("text") ?: "")
                    "scroll" -> ScreenAction.Scroll(com.konglong.kbot.core.screen.ScrollDirection.valueOf(i.getStringExtra("dir") ?: "DOWN"))
                    else -> error("未知动作")
                }
                module.shellActuator.perform(target, action).toString()
            }
            "shot" -> {
                val d = i.getIntExtra("display", 0)
                val shot = module.shellCapturer.capture(if (d == 0) DisplayTarget.Main else DisplayTarget.Virtual(d)) ?: return "没拿到截图"
                val f = File(context.filesDir, "debug").apply { mkdirs() }.resolve("shot-$d.${if (shot.mediaType.endsWith("png")) "png" else "jpg"}")
                f.writeBytes(shot.bytes)
                "截图 ${shot.width}x${shot.height} ${shot.mediaType} ${shot.bytes.size}B -> ${f.absolutePath}"
            }
            else -> "未知 op: $op"
        }
    }

    private fun log(msg: String) { Log.i("KbotShellDebug", msg) }
}
