package com.konglong.kbot.live

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.konglong.kbot.core.live.*
import com.konglong.kbot.core.confirm.ConfirmationDecision
import com.konglong.kbot.core.confirm.ConfirmationGate
import com.konglong.kbot.core.confirm.ConfirmationRequest
import com.konglong.kbot.core.metrics.ActionProbe
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.screen.DisplayArbiter
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.ScreenControllerFactory
import com.konglong.kbot.core.screen.SensitivityClassifier
import com.konglong.kbot.core.realtime.*
import com.konglong.kbot.core.tool.ToolCall
import com.konglong.kbot.core.tool.ToolContext
import com.konglong.kbot.core.tool.ToolGroups
import com.konglong.kbot.core.tool.ToolRegistry
import com.konglong.kbot.core.tools.phone.PhoneTools
import com.konglong.kbot.device.DeviceModule
import com.konglong.kbot.realtime.AndroidDuplexAudio
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import com.konglong.kbot.device.overlay.LiveOverlay
import com.konglong.kbot.voice.VoiceModule
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.UUID

internal const val TAG = "KBotLive"

/** 应用级 Live 所有者。Activity 仅负责可见时授权并打开设置，任务不依赖 Compose 页面存活。 */
class LiveHost(
    private val app: Context,
    private val arbiter: DisplayArbiter,
    private val classifier: SensitivityClassifier,
    private val device: DeviceModule,
    private val screens: ScreenControllerFactory,
    private val registeredTools: ToolRegistry,
    callProvider: RealtimeCallProvider = QwenWebSocketProvider(),
) {
    internal val routes = CloudRoutes(app, callProvider)
    internal var activeRoute = CloudRoute.DIRECT
        private set
    internal var sharing = false
        private set
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var current: Job? = null
    private var pending: CompletableDeferred<Boolean>? = null
    private var token: String? = null
    private var micReady = false
    private var cloudJob: Job? = null
    private val phaseState = MutableStateFlow<CallPhase?>(null)
    val cloudPhase = phaseState.asStateFlow()
    private val cloudProblemState = MutableStateFlow<String?>(null)
    val cloudProblem = cloudProblemState.asStateFlow()
    private val approvals = CloudConfirmation()
    private val service get() = Intent(app, LiveMicService::class.java)
    private val feedback = MutableStateFlow<String?>(null)
    val notice = feedback.asStateFlow()

    suspend fun open(activity: Activity, mic: Boolean, mode: VoiceMode) {
        if (pending != null || cloudJob != null || phaseState.value != null) return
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

    internal fun ready(id: String, success: Boolean): Boolean {
        if (token != id || pending?.complete(success) != true) return false
        micReady = success
        return true
    }
    internal fun micLost(id: String) { if (token == id) end() }

    internal fun startCloudCall(route: CloudRoute, workspace: String, apiKey: String, shareScreen: Boolean): Boolean {
        val provider = routes.provider(route)
        if (provider == null) {
            cloudProblemState.value = "这种连接方式需要先配置自托管网关。"
            return false
        }
        if (cloudJob != null || current?.isActive == true || token != null) {
            cloudProblemState.value = "上一次 Live 还没结束，请先退出再拨号。"
            return false
        }
        val phoneTools = if (shareScreen) ToolRegistry(
            registeredTools.forGroups(setOf(ToolGroups.PHONE)).all.filter { it.spec.name != RAW_SCREENSHOT_TOOL },
        ) else ToolRegistry(emptyList())
        val functions = phoneTools.specs().map { RealtimeFunction(it.name, it.description, it.inputSchema) }
        val sessionId = "live-${UUID.randomUUID()}"
        val callRequest = RealtimeCallRequest(workspace, apiKey, functions)
        if (!QwenCall.validWorkspace(workspace) || !route.valid(apiKey)) {
            cloudProblemState.value = "请检查北京业务空间 ID 和当前连接方式的凭证。"
            return false
        }
        if (shareScreen && device.screenContextChanges == null) {
            cloudProblemState.value = "屏幕共享需要先开启 KBot 无障碍服务。"
            return false
        }
        cloudProblemState.value = null
        activeRoute = route
        sharing = shareScreen
        phaseState.value = CallPhase.CONNECTING
        val consent = if (shareScreen) ScreenShareConsent.grantForCurrentCall() else null
        // Assign ownership before the first suspension; hang-up also cancels foreground-service setup.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (!prepareMic()) throw CallFailure(CallIssue.AUDIO)
                if (consent != null) device.observeScreenContext(true)
                val trace: (String) -> Unit = { Log.d(TAG, it) }
                runCloudConnections(provider, { routes.request(route, callRequest) }, phoneTools, sessionId, consent, trace)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val issue = (e as? CallFailure)?.issue ?: CallIssue.NETWORK
                Log.w(TAG, "cloud=failed issue=$issue")
                cloudProblemState.value = when (issue) {
                    CallIssue.AUTH -> "请检查网关访问码、空间 ID、临时密钥和实时模型权限。"
                    CallIssue.PROTOCOL -> "实时服务协议或模型配置不匹配。"
                    CallIssue.TIMEOUT -> "连接超时，自动恢复次数已用完。"
                    CallIssue.NETWORK -> "实时连接中断，自动恢复次数已用完；工具和旧音频没有重放。"
                    CallIssue.OVERLOAD -> "实时会话积压，已安全停止。"
                    CallIssue.AUDIO -> "音频设备不可用，请检查权限和设备占用。"
                }
            } finally {
                sharing = false
                consent?.revoke()
                device.observeScreenContext(false)
                approvals.deny()
                phaseState.value = null
                cloudJob = null
                releaseMic()
                Log.i(TAG, "cloud=closed")
            }
        }
        cloudJob = job
        job.start()
        Log.i(TAG, "cloud=starting provider=${provider.id} screenShare=$shareScreen phoneTools=${phoneTools.all.size}")
        return true
    }

    internal suspend fun runCloudConnections(
        provider: RealtimeCallProvider,
        request: suspend () -> RealtimeCallRequest,
        phoneTools: ToolRegistry,
        sessionId: String,
        consent: ScreenShareConsent?,
        trace: (String) -> Unit,
    ) {
        val seen = SeenScreen()
        val dispatch = ToolDispatchGate(
            executor = RealtimeToolExecutor { tool ->
                val call = CallEvent.ToolCall(tool.id, "", tool.name, tool.payload)
                executePhoneTool(call, phoneTools, sessionId, consent, seen, trace)
            },
            allowedTools = phoneTools.all.mapTo(linkedSetOf()) { it.spec.name },
            trace = trace,
        )
        withContext(Dispatchers.IO) {
            CloudConnections(
                provider = provider,
                request = request,
                audio = { AndroidDuplexAudio.open(CoroutineScope(currentCoroutineContext()), trace) },
                screen = consent?.let { grant -> { session -> streamScreen(session, grant, seen, trace) } },
                dispatch = dispatch,
                log = trace,
                seen = seen,
            ).run { phaseState.value = it }
        }
    }

    fun endCloudCall() {
        cloudJob?.cancel()
        approvals.deny()
    }

    private suspend fun executePhoneTool(
        request: CallEvent.ToolCall,
        phoneTools: ToolRegistry,
        sessionId: String,
        consent: ScreenShareConsent?,
        seen: SeenScreen,
        trace: (String) -> Unit,
    ): String {
        val tool = phoneTools[request.name] ?: return "Tool is not allowed. Do not retry."
        val input = try { Json.parseToJsonElement(request.arguments).jsonObject }
        catch (_: Exception) { return "Invalid tool arguments. Do not retry." }
        val shared = SharedScreen(screens.create(DisplayTarget.Main), surface, checkNotNull(consent), seen)
        val context = object : ToolContext {
            override val sessionId = sessionId
            override val botId = sessionId
            override val confirmations = ConfirmationGate {
                trace("confirmation=required kind=${it.kind}")
                askOnScreen(it).also { decision -> trace("confirmation=resolved decision=$decision") }
            }
            override suspend fun screen() = shared
        }
        val lease = arbiter.acquire(DisplayTarget.Main, sessionId)
        try {
            trace("tool=start name=${request.name}")
            val probe = ActionProbe()
            val result = withContext(probe) { tool.execute(ToolCall(request.callId, request.name, input), context) }
            trace("tool=timed ${probe.finish(request.name).line()}")
            val output = result.content.filterIsInstance<ContentBlock.Text>().joinToString("\n") { it.text }
            if (result.isError) trace("tool=denied_or_failed name=${request.name}")
            shared.shown(output)
            return output.ifBlank { if (result.isError) "Action denied or failed. Do not retry without a new screen check." else "Action completed." }
        } finally { lease.release() }
    }

    private val surface = object : ShareSurface {
        override fun locked() = device.screenLocked()
        override fun canOperate(pkg: String?) = device.canShareWindow(pkg)
        override fun canFrame(pkg: String?) = device.canShareFrame(pkg)
    }

    /** 确认卡片弹在当前应用上面，用户不用切回 kbot；卡片弹不出来或中途锁屏都算拒绝。 */
    private suspend fun askOnScreen(request: ConfirmationRequest): ConfirmationDecision = withContext(Dispatchers.Main) {
        val card = device.showConfirmCard(request.summary) { approvals.resolve(request.id, it) }
            ?: return@withContext ConfirmationDecision.DENIED
        val lock = launch {
            while (!device.screenLocked()) delay(POLL_MS)
            approvals.deny()
        }
        try {
            approvals.ask(request)
        } finally {
            lock.cancel()
            card.close()
        }
    }

    private suspend fun streamScreen(
        transport: RealtimeCallSession,
        consent: ScreenShareConsent,
        seen: SeenScreen,
        trace: (String) -> Unit,
    ) {
        val changes = device.screenContextChanges ?: throw CallFailure(CallIssue.PROTOCOL)
        val observer = device.createScreenContextReader()
        ScreenStream(
            changes = changes,
            connected = { device.screenContextChanges === changes },
            read = { observer.read(DisplayTarget.Main) },
            shoot = { screens.create(DisplayTarget.Main).screenshot() },
            surface = surface, consent = consent, seen = seen,
            clock = SystemClock::elapsedRealtime, trace = trace,
        ).run(transport)
    }

    fun end() {
        pending?.complete(false)
        current?.cancel()
        cloudJob?.cancel()
        approvals.deny()
        releaseMic()
    }

    private fun releaseMic() {
        if (token == null) return
        token = null
        // 服务还没来得及进入前台就停掉，系统会让应用崩溃。这时不停它：它进入前台后发现口令对不上，会自己退出
        if (micReady) app.stopService(service)
        micReady = false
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
        const val RAW_SCREENSHOT_TOOL = "take_screenshot"
    }
}
