package com.konglong.kbot.shell.host

import android.content.ClipData
import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.os.IBinder
import android.os.SystemClock
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import java.lang.reflect.Method

/**
 * 小进程里要用的系统隐藏接口，全部走反射。小进程由 app_process 直接启动，不经过应用的
 * 隐藏 API 限制，所以这些调用在 shell 身份下能用；不同安卓版本的签名有出入，这里按参数类型找方法。
 */
internal object HiddenApi {
    const val SHELL_PACKAGE = "com.android.shell"

    /** 系统服务的 Binder，如 "clipboard"。 */
    fun service(name: String): IBinder {
        val sm = Class.forName("android.os.ServiceManager")
        return sm.getMethod("getService", String::class.java).invoke(null, name) as? IBinder
            ?: error("拿不到系统服务 $name")
    }

    /** 用 shell 的包名冒充调用方，建一个能创建虚拟屏的 DisplayManager。 */
    fun displayManager(): DisplayManager {
        val at = Class.forName("android.app.ActivityThread")
        val thread = at.getMethod("systemMain").invoke(null)
        val sysCtx = at.getMethod("getSystemContext").invoke(thread) as Context
        val ctx = ShellContext(sysCtx)
        val ctor = DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
        ctor.isAccessible = true
        return ctor.newInstance(ctx)
    }

    /** 报 shell 的包名，系统会据此检查调用方 uid 是否拥有这个包。 */
    private class ShellContext(base: Context) : ContextWrapper(base) {
        override fun getPackageName(): String = SHELL_PACKAGE
        override fun getOpPackageName(): String = SHELL_PACKAGE
        override fun getAttributionTag(): String? = null
        override fun getApplicationContext(): Context = this
    }

    // ---- 输入注入 ----

    private val injector: (InputEvent) -> Unit by lazy { buildInjector() }

    private fun buildInjector(): (InputEvent) -> Unit {
        val managerClass = Class.forName("android.hardware.input.InputManager")
        val instance: Any = runCatching {
            Class.forName("android.hardware.input.InputManagerGlobal").getMethod("getInstance").invoke(null)!!
        }.getOrElse { managerClass.getMethod("getInstance").invoke(null)!! }
        val inject: Method = instance.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        return { e -> inject.invoke(instance, e, 0) } // 0 = 异步
    }

    private val setDisplayId: Method by lazy { InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType) }

    fun inject(event: InputEvent, displayId: Int) {
        setDisplayId.invoke(event, displayId)
        injector(event)
    }

    fun motion(downTime: Long, action: Int, x: Float, y: Float, displayId: Int) {
        val e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
        e.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
        try {
            inject(e, displayId)
        } finally {
            e.recycle()
        }
    }

    fun key(displayId: Int, code: Int, action: Int, meta: Int = 0) {
        val now = SystemClock.uptimeMillis()
        val e = KeyEvent(now, now, action, code, 0, meta, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, android.view.InputDevice.SOURCE_KEYBOARD)
        inject(e, displayId)
    }

    fun keyPress(displayId: Int, code: Int, meta: Int = 0) {
        key(displayId, code, KeyEvent.ACTION_DOWN, meta)
        key(displayId, code, KeyEvent.ACTION_UP, meta)
    }

    /** 把字符直接翻成按键事件注入；只能打出键盘布局里有的字符。 */
    fun typeAsKeys(displayId: Int, text: String): Boolean {
        val events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray()) ?: return false
        events.forEach { inject(it, displayId) }
        return true
    }

    // ---- 剪贴板 ----

    /** 以 shell 的名义写剪贴板。参数个数随版本不同，按类型填。 */
    fun setClipboardText(text: String) {
        val (clip, method) = clipboardMethod("setPrimaryClip")
        invokeClipboard(method, ClipData.newPlainText("kbot", text), clip)
    }

    /** 尽力清掉刚才写的内容，避免输入的敏感文字留在剪贴板里。 */
    fun clearClipboard() {
        runCatching {
            val (clip, method) = clipboardMethod("clearPrimaryClip")
            invokeClipboard(method, null, clip)
        }
    }

    private fun clipboardMethod(name: String): Pair<Any, Method> {
        val stub = Class.forName("android.content.IClipboard\$Stub")
        val clip = stub.getMethod("asInterface", IBinder::class.java).invoke(null, service("clipboard"))!!
        val m = clip.javaClass.methods.first { it.name == name }
        return clip to m
    }

    private fun invokeClipboard(m: Method, data: ClipData?, target: Any) {
        var strings = 0
        var ints = 0
        val args = m.parameterTypes.map { t ->
            when {
                t == ClipData::class.java -> data
                t == String::class.java -> if (strings++ == 0) SHELL_PACKAGE else null // 调用方包名、归因标签
                t == Int::class.javaPrimitiveType -> 0.also { ints++ } // 用户 id、设备 id
                else -> null
            }
        }
        m.invoke(target, *args.toTypedArray())
    }
}
