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
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.screen.DisplayArbiter
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.ScreenControllerFactory
import com.konglong.kbot.core.screen.ScreenController
import com.konglong.kbot.core.screen.ScreenAction
import com.konglong.kbot.core.screen.Screenshot
import com.konglong.kbot.core.screen.ActionOutcome
import com.konglong.kbot.core.screen.ScreenSnapshot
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
    private var cloudJob: Job? = null
    private val phaseState = MutableStateFlow<CallPhase?>(null)
    val cloudPhase = phaseState.asStateFlow()
    private val cloudProblemState = MutableStateFlow<String?>(null)
    val cloudProblem = cloudProblemState.asStateFlow()
    private val confirmationState = MutableStateFlow<ConfirmationRequest?>(null)
    val cloudConfirmation = confirmationState.asStateFlow()
    @Volatile private var confirmationWait: Pair<String, CompletableDeferred<ConfirmationDecision>>? = null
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

    internal fun ready(id: String, success: Boolean) = token == id && pending?.complete(success) == true
    internal fun micLost(id: String) { if (token == id) end() }

    internal fun startCloudCall(route: CloudRoute, workspace: String, apiKey: String, shareScreen: Boolean): Boolean {
        val provider = routes.provider(route) ?: return false
        if (cloudJob != null || current != null || token != null) return false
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
                confirmationWait?.second?.complete(ConfirmationDecision.DENIED)
                confirmationWait = null
                confirmationState.value = null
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
        val dispatch = ToolDispatchGate(
            screenRevision = { device.screenContextChanges?.value ?: -1 },
            executor = RealtimeToolExecutor { tool ->
                val call = CallEvent.ToolCall(tool.id, "", tool.name, tool.payload)
                executePhoneTool(call, phoneTools, sessionId, consent, tool.screenRevision, trace)
            },
            allowedTools = phoneTools.all.mapTo(linkedSetOf()) { it.spec.name },
            trace = trace,
        )
        withContext(Dispatchers.IO) {
            CloudConnections(
                provider = provider,
                request = request,
                audio = { AndroidDuplexAudio.open(CoroutineScope(currentCoroutineContext()), trace) },
                screen = consent?.let { grant -> { session -> streamScreenContext(session, grant, trace) } },
                dispatch = dispatch,
                log = trace,
            ).run { phaseState.value = it }
        }
    }

    fun endCloudCall() {
        cloudJob?.cancel()
        confirmationWait?.second?.complete(ConfirmationDecision.DENIED)
    }

    fun resolveCloudConfirmation(id: String, approved: Boolean) {
        val waiting = confirmationWait ?: return
        if (waiting.first != id) return
        confirmationState.value = null
        waiting.second.complete(if (approved) ConfirmationDecision.APPROVED else ConfirmationDecision.DENIED)
    }

    private suspend fun executePhoneTool(
        request: CallEvent.ToolCall,
        phoneTools: ToolRegistry,
        sessionId: String,
        consent: ScreenShareConsent?,
        expectedRevision: Long,
        trace: (String) -> Unit,
    ): String {
        val tool = phoneTools[request.name] ?: return "Tool is not allowed. Do not retry."
        val input = try { Json.parseToJsonElement(request.arguments).jsonObject }
        catch (_: Exception) { return "Invalid tool arguments. Do not retry." }
        val context = object : ToolContext {
            override val sessionId = sessionId
            override val botId = sessionId
            override val confirmations = ConfirmationGate { askCloudConfirmation(it) }
            override suspend fun screen() = SharedScreenController(
                delegate = screens.create(DisplayTarget.Main),
                consent = checkNotNull(consent),
                expectedRevision = expectedRevision,
            )
        }
        val lease = arbiter.acquire(DisplayTarget.Main, sessionId)
        try {
            trace("tool=start name=${request.name}")
            val result = tool.execute(ToolCall(request.callId, request.name, input), context)
            val output = result.content.filterIsInstance<ContentBlock.Text>().joinToString("\n") { it.text }
            if (result.isError) trace("tool=denied_or_failed name=${request.name}")
            return output.ifBlank { if (result.isError) "Action denied or failed. Do not retry without a new screen check." else "Action completed." }
        } finally { lease.release() }
    }

    private inner class SharedScreenController(
        private val delegate: com.konglong.kbot.core.screen.ScreenController,
        private val consent: ScreenShareConsent,
        private val expectedRevision: Long,
    ) : ScreenController {
        override val target = delegate.target
        private var lastRevision = -1L
        private var lastSnapshot: ScreenSnapshot? = null
        private val projector = ScreenContextProjector()

        override suspend fun read(): ScreenSnapshot {
            check(consent.permitsCapture()) { "屏幕共享已停止" }
            val revision = device.screenContextChanges?.value ?: error("无障碍观察已断开")
            val raw = delegate.read()
            check(raw.packageName != app.packageName && projector.allowsVisualFrame(raw, consent))
            val safe = projector.sanitizeForTools(raw, consent)
                ?: error("当前页面无法安全共享，手机工具已拒绝读取")
            check(device.screenContextChanges?.value == revision) { "读取期间屏幕已变化，请重新读取" }
            lastRevision = revision
            lastSnapshot = safe
            return safe
        }

        override suspend fun perform(action: ScreenAction): ActionOutcome {
            // Navigation tools may have used their cached snapshot; always bind them to this call's current window.
            if (lastSnapshot == null) read()
            val revision = device.screenContextChanges?.value ?: return ActionOutcome(false, "屏幕观察已断开")
            if (!consent.permitsCapture() || revision != expectedRevision || revision != lastRevision || lastSnapshot == null) {
                return ActionOutcome(false, "屏幕版本已变化，请先重新读取")
            }
            currentCoroutineContext().ensureActive()
            return delegate.perform(action)
        }

        override suspend fun screenshot(): Screenshot? {
            val snapshot = lastSnapshot ?: return null
            if (!consent.permitsCapture() || device.screenContextChanges?.value != lastRevision ||
                !projector.allowsVisualFrame(snapshot, consent)) return null
            return delegate.screenshot()?.takeIf { it.bytes.size <= MAX_TOOL_SCREENSHOT_BYTES }
        }
    }

    private suspend fun askCloudConfirmation(request: ConfirmationRequest): ConfirmationDecision {
        val deferred = CompletableDeferred<ConfirmationDecision>()
        confirmationWait = request.id to deferred
        confirmationState.value = request
        Log.i(TAG, "confirmation=required kind=${request.kind}")
        return try { withTimeoutOrNull(CONFIRM_TIMEOUT_MS) { deferred.await() } ?: ConfirmationDecision.DENIED }
        finally {
            if (confirmationWait?.first == request.id) confirmationWait = null
            if (confirmationState.value?.id == request.id) confirmationState.value = null
        }
    }

    private suspend fun streamScreenContext(
        transport: RealtimeCallSession,
        consent: ScreenShareConsent,
        trace: (String) -> Unit,
    ) {
        val changes = device.screenContextChanges ?: return
        val projector = ScreenContextProjector()
        val limiter = VisualFrameGate()
        val observer = device.createScreenContextReader()
        var lastCaptureAt = 0L
        changes.collectLatest { revision ->
            transport.invalidateScreen()
            delay(SCREEN_DEBOUNCE_MS)
            fun current() = consent.permitsCapture() && device.screenContextChanges === changes && changes.value == revision
            if (!current()) return@collectLatest
            try {
                val snapshot = observer.read(DisplayTarget.Main)
                val frame = projector.project(revision, snapshot, consent)
                if (!current() || frame == null || frame.packageName == app.packageName ||
                    !projector.allowsVisualFrame(snapshot, consent)) {
                    trace("screen=blocked revision=$revision")
                    return@collectLatest
                }
                // Same visible labels can still correspond to different Android nodes. Always bind the new revision.
                transport.sendScreenContext(revision, "app=${frame.packageName} revision=$revision\n${frame.content}")
                trace("screen=context revision=$revision chars=${frame.content.length}")
                delay((lastCaptureAt + SCREEN_MIN_INTERVAL_MS - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                if (!current()) return@collectLatest
                lastCaptureAt = SystemClock.elapsedRealtime()
                val shot = screens.create(DisplayTarget.Main).screenshot() ?: return@collectLatest
                if (current() && shot.mediaType == "image/jpeg" && limiter.accept(shot.bytes, lastCaptureAt)) {
                    transport.sendVisualFrame(shot.bytes)
                    trace("screen=frame revision=$revision bytes=${shot.bytes.size}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: CallFailure) {
                throw e
            } catch (e: Exception) {
                trace("screen=unavailable type=${e.javaClass.simpleName}")
            }
        }
    }
    fun end() {
        pending?.complete(false)
        current?.cancel()
        cloudJob?.cancel()
        confirmationWait?.second?.complete(ConfirmationDecision.DENIED)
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
        const val SCREEN_DEBOUNCE_MS = 350L
        const val SCREEN_MIN_INTERVAL_MS = 1_000L
        const val CONFIRM_TIMEOUT_MS = 45_000L
        const val RAW_SCREENSHOT_TOOL = "take_screenshot"
        const val MAX_TOOL_SCREENSHOT_BYTES = 190 * 1024
    }
}
