package com.konglong.kbot.live

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.konglong.kbot.core.live.*
import com.konglong.kbot.core.screen.DisplayArbiter
import com.konglong.kbot.core.screen.SensitivityClassifier
import com.konglong.kbot.core.tool.ToolRegistry
import com.konglong.kbot.core.tools.phone.PhoneTools
import com.konglong.kbot.device.overlay.LiveOverlay
import com.konglong.kbot.voice.VoiceModule
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.UUID

internal const val TAG = "KBotLive"

/** 应用级 Live 所有者。Activity 仅负责可见时授权并打开设置，任务不依赖 Compose 页面存活。 */
class LiveHost(private val app: Context, private val arbiter: DisplayArbiter, private val classifier: SensitivityClassifier) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var current: Job? = null
    private var pending: CompletableDeferred<Boolean>? = null
    private var token: String? = null
    private val service get() = Intent(app, LiveMicService::class.java)
    private val feedback = MutableStateFlow<String?>(null)
    val notice = feedback.asStateFlow()

    suspend fun open(activity: Activity, mic: Boolean, mode: VoiceMode) {
        if (pending != null) return
        current?.cancelAndJoin()
        feedback.value = null
        var launched = false
        try {
            if (mic && !prepareMic()) {
                feedback.value = "无法启动麦克风，请检查录音权限，或选择仅用按钮。"
                return
            }
            currentCoroutineContext().ensureActive()
            if (!activity.hasWindowFocus() || activity.isFinishing || activity.isDestroyed) {
                feedback.value = "请在前台重新开启 Live。"
                return
            }
            activity.startActivity(Intent(Settings.ACTION_DISPLAY_SETTINGS).setPackage(DarkTheme.PACKAGE))
            current = scope.launch { runSession(mic, mode) }
            launched = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "start=failed type=${e.javaClass.simpleName}")
            feedback.value = "无法开启系统显示设置，请使用练习模式。"
        } finally {
            if (!launched) releaseMic()
        }
    }

    private suspend fun prepareMic(): Boolean {
        val id = UUID.randomUUID().toString()
        val wait = CompletableDeferred<Boolean>()
        token = id
        pending = wait
        try {
            app.startForegroundService(service.putExtra(LiveMicService.TOKEN, id))
            return withTimeoutOrNull(START_TIMEOUT_MS) { wait.await() } == true && token == id
        } finally {
            pending = null
        }
    }

    internal fun ready(id: String, success: Boolean) = token == id && pending?.complete(success) == true
    internal fun micLost(id: String) { if (token == id) end() }
    fun end() {
        pending?.complete(false)
        current?.cancel()
        releaseMic()
    }

    private fun releaseMic() {
        if (token == null) return
        token = null
        app.stopService(service)
    }

    private suspend fun runSession(mic: Boolean, mode: VoiceMode) {
        try {
            withTimeoutOrNull(SESSION_MS) { show(mic, mode) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "session=failed type=${e.javaClass.simpleName}")
            feedback.value = "无法显示 Live 胶囊，请检查无障碍服务。"
        } finally {
            releaseMic()
            Log.i(TAG, "overlay=closed")
        }
    }

    private suspend fun show(mic: Boolean, mode: VoiceMode) = coroutineScope {
        lateinit var turn: LiveInteraction
        val overlay = checkNotNull(LiveOverlay.create(
            command = { turn.send(it) }, listen = if (mic) ({ turn.toggleMic() }) else null, close = ::end,
        ))
        // 使用短生命周期工具实例，避免把设置页快照留在全局工具缓存。
        val tools = ToolRegistry(PhoneTools.create(classifier, app.packageName))
        val target = SettingsTarget(overlay.settings, arbiter, tools) { Log.d(TAG, it) }
        turn = LiveInteraction(this, target, VoiceModule(app), SystemClock::elapsedRealtime, mode,
            screen = ScreenContextEngine(overlay.settings.changes) { Log.d(TAG, it) }) { Log.d(TAG, it) }
        var render: Job? = null
        try {
            if (withTimeoutOrNull(START_TIMEOUT_MS) {
                    while (!overlay.inSettings()) delay(POLL_MS)
                    true
                } != true) {
                feedback.value = "未能连接系统设置，请检查无障碍服务。"
                return@coroutineScope
            }
            Log.i(TAG, "overlay=opened mic=$mic")
            render = launch {
                combine(turn.state, turn.message, turn.capturing, ::Triple).collect { (state, line, active) ->
                    overlay.render(state, line, active)
                }
            }
            monitor(overlay, turn)
        } finally {
            render?.cancel()
            turn.close()
            overlay.hide()
        }
    }

    private suspend fun monitor(overlay: LiveOverlay, turn: LiveInteraction) {
        var missingSince: Long? = null
        val changes = overlay.settings.changes
        var seen = changes.value
        while (overlay.connected()) {
            withTimeoutOrNull(POLL_MS) { changes.first { it != seen } }
            seen = changes.value
            if (!overlay.connected()) break
            val state = turn.state.value
            if (!overlay.inSettings()) {
                // 切换深色主题会重建设置窗口。只给已经派发、正在复核的动作留出重建时间。
                val now = SystemClock.elapsedRealtime()
                val start = missingSince ?: now.also { missingSince = it }
                if (state.phase != LivePhase.VERIFYING || now - start >= REBUILD_MS) break
                Log.d(TAG, "verify=window_rebuilding")
                continue
            }
            missingSince = null
            if (state.phase == LivePhase.PENDING && state.mark?.let { !overlay.stillAt(it) } == true) {
                Log.d(TAG, "anchor=invalidated")
                turn.send(LiveIntent.Stop)
            }
        }
    }

    private companion object {
        const val REBUILD_MS = 1_500L
        const val POLL_MS = 250L
        const val START_TIMEOUT_MS = 5_000L
        const val SESSION_MS = 5 * 60_000L
    }
}
