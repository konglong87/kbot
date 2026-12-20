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
import java.util.concurrent.atomic.AtomicLong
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
    private val callProvider: RealtimeCallProvider = QwenWebSocketProvider(),
) {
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

    suspend fun startCloudCall(workspace: String, apiKey: String, shareScreen: Boolean): Boolean {
        if (cloudJob != null || current != null || token != null) return false
        val request = RealtimeCallRequest(workspace, apiKey, emptyList())
        if (!callProvider.supports(request)) {
            cloudProblemState.value = "请输入北京业务空间 ID 和后端签发的 st- 临时 API Key。"
            return false
        }
        cloudProblemState.value = null
        phaseState.value = CallPhase.CONNECTING
        if (shareScreen && device.screenContextChanges == null) {
            phaseState.value = null
            cloudProblemState.value = "屏幕共享需要先开启 KBot 无障碍服务。"
            return false
        }
        if (!prepareMic()) {
            phaseState.value = null
            cloudProblemState.value = "前台麦克风服务未能启动，请检查权限并重试。"
            return false
        }
        val consent = if (shareScreen) ScreenShareConsent.grantForCurrentCall() else null
        val phoneTools = if (shareScreen) ToolRegistry(
            registeredTools.forGroups(setOf(ToolGroups.PHONE)).all.filter { it.spec.name != RAW_SCREENSHOT_TOOL },
        ) else ToolRegistry(emptyList())
        val functions = phoneTools.specs().map { RealtimeFunction(it.name, it.description, it.inputSchema) }
        val sessionId = "live-${UUID.randomUUID()}"
        val callRequest = RealtimeCallRequest(workspace, apiKey, functions)
        try { callProvider.create(callRequest).close() } catch (e: Exception) {
            phaseState.value = null
            cloudProblemState.value = "业务空间或 API Key 格式不正确。"
            releaseMic()
            return false
        }
        cloudJob = scope.launch {
            try {
                val trace: (String) -> Unit = { Log.d(TAG, it) }
                runCloudConnections(workspace, apiKey, functions, phoneTools, sessionId, consent, trace)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val issue = (e as? CallFailure)?.issue ?: CallIssue.NETWORK
                Log.w(TAG, "cloud=failed issue=$issue")
                cloudProblemState.value = when (issue) {
                    CallIssue.AUTH -> "百炼鉴权失败，请检查 Key 和实时模型权限。"
                    CallIssue.PROTOCOL -> "实时服务协议或模型配置不匹配。"
                    CallIssue.TIMEOUT -> "连接超时，自动恢复次数已用完。"
                    CallIssue.NETWORK -> "实时连接中断，自动恢复次数已用完；工具和旧音频没有重放。"
                    CallIssue.OVERLOAD -> "实时会话积压，已安全停止。"
                    CallIssue.AUDIO -> "音频设备不可用，请检查权限和设备占用。"
                }
            } finally {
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
        if (consent != null) device.observeScreenContext(true)
        Log.i(TAG, "cloud=starting provider=${callProvider.id} screenShare=$shareScreen phoneTools=${phoneTools.all.size}")
        return true
    }

    private suspend fun runCloudConnections(
        workspace: String,
        apiKey: String,
        functions: List<RealtimeFunction>,
        phoneTools: ToolRegistry,
        sessionId: String,
        consent: ScreenShareConsent?,
        trace: (String) -> Unit,
    ) {
        val retry = ReconnectPolicy()
        val sharedRevision = AtomicLong(-1)
        val dispatch = ToolDispatchGate(
            screenRevision = { device.screenContextChanges?.value ?: -1 },
            executor = RealtimeToolExecutor { tool ->
                val call = CallEvent.ToolCall(tool.id, "", tool.name, tool.payload)
                executePhoneTool(call, phoneTools, sessionId, consent, trace)
            },
            allowedTools = phoneTools.all.mapTo(linkedSetOf()) { it.spec.name },
            trace = trace,
        )
        while (currentCoroutineContext().isActive) {
            val request = RealtimeCallRequest(workspace, apiKey, functions)
            val session = callProvider.create(request)
            var screenJob: Job? = null
            try {
                if (!session.capabilities.audioInput || !session.capabilities.audioOutput) {
                    throw CallFailure(CallIssue.PROTOCOL)
                }
                if (consent != null && (!session.capabilities.screenContext || !session.capabilities.visualFrames)) {
                    throw CallFailure(CallIssue.PROTOCOL)
                }
                if (functions.isNotEmpty() && !session.capabilities.functionCalls) {
                    throw CallFailure(CallIssue.PROTOCOL)
                }
                session.setScreenContextDeliveredListener(sharedRevision::set)
                if (consent != null) screenJob = scope.launch(Dispatchers.IO) {
                    streamScreenContext(session, consent, trace)
                }
                withContext(Dispatchers.IO) {
                    session.run(
                        runtime = object : RealtimeCallRuntime {
                            override val trace = trace
                            override val createPcmAudio: (suspend () -> DuplexAudio)? = {
                                AndroidDuplexAudio.open(CoroutineScope(currentCoroutineContext()), trace)
                            }
                            override val executeTool: suspend (CallEvent.ToolCall) -> String = { call ->
                                dispatch.dispatch(RealtimeToolRequest(
                                    id = call.callId,
                                    screenRevision = sharedRevision.get(),
                                    name = call.name,
                                    payload = call.arguments,
                                )).toAgentMessage()
                            }
                        },
                        report = { phaseState.value = it },
                    )
                }
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: CallFailure) {
                if (e.issue != CallIssue.NETWORK && e.issue != CallIssue.TIMEOUT) throw e
                val wait = retry.nextDelayMs() ?: throw e
                phaseState.value = CallPhase.CONNECTING
                trace("reconnect=scheduled provider=${callProvider.id} attempt=${retry.attemptCount} delayMs=$wait replay=false")
                screenJob?.cancelAndJoin()
                delay(wait)
            } finally {
                screenJob?.cancel()
                session.close()
            }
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
    ) : ScreenController {
        override val target = delegate.target
        private var lastRevision = -1L
        private var lastSnapshot: ScreenSnapshot? = null
        private val projector = ScreenContextProjector()

        override suspend fun read(): ScreenSnapshot {
            check(consent.permitsCapture()) { "屏幕共享已停止" }
            val revision = device.screenContextChanges?.value ?: error("无障碍观察已断开")
            val safe = projector.sanitizeForTools(delegate.read(), consent)
                ?: error("当前页面无法安全共享，手机工具已拒绝读取")
            check(device.screenContextChanges?.value == revision) { "读取期间屏幕已变化，请重新读取" }
            lastRevision = revision
            lastSnapshot = safe
            return safe
        }

        override suspend fun perform(action: ScreenAction): ActionOutcome {
            val revision = device.screenContextChanges?.value ?: return ActionOutcome(false, "屏幕观察已断开")
            if (!consent.permitsCapture() || revision != lastRevision || lastSnapshot == null) {
                return ActionOutcome(false, "屏幕版本已变化，请先重新读取")
            }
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
        var previousDigest: String? = null
        var lastCaptureAt = 0L
        changes.onStart { emit(changes.value) }.collectLatest { revision ->
            delay(SCREEN_DEBOUNCE_MS)
            if (!consent.permitsCapture()) return@collectLatest
            try {
                val snapshot = observer.read(DisplayTarget.Main)
                val screen = screens.create(DisplayTarget.Main)
                val frame = projector.project(revision, snapshot, consent)
                if (frame == null || frame.packageName == app.packageName) {
                    trace("screen=blocked revision=$revision")
                    return@collectLatest
                }
                val now = SystemClock.elapsedRealtime()
                if (now - lastCaptureAt < SCREEN_MIN_INTERVAL_MS) {
                    if (frame.digest != previousDigest) {
                        transport.sendScreenContext(frame.revision, "app=${frame.packageName} revision=${frame.revision}\n${frame.content}")
                        previousDigest = frame.digest
                    }
                    return@collectLatest
                }
                if (!projector.allowsVisualFrame(snapshot, consent)) {
                    trace("screen=frame_blocked reason=sensitive_or_editable revision=$revision")
                    return@collectLatest
                }
                val shot = screen.screenshot() ?: return@collectLatest
                if (device.screenContextChanges?.value != revision) {
                    trace("screen=frame_dropped reason=stale revision=$revision")
                    return@collectLatest
                }
                if (shot.mediaType != "image/jpeg") return@collectLatest
                if (frame.digest != previousDigest) {
                    transport.sendScreenContext(frame.revision, "app=${frame.packageName} revision=${frame.revision}\n${frame.content}")
                    previousDigest = frame.digest
                    trace("screen=context revision=$revision chars=${frame.content.length}")
                }
                if (limiter.accept(shot.bytes, now)) {
                    transport.sendVisualFrame(shot.bytes)
                    lastCaptureAt = now
                    trace("screen=frame revision=$revision bytes=${shot.bytes.size}")
                }
            } catch (e: CancellationException) {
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

private fun ToolDispatchResult.toAgentMessage(): String = when (status) {
    ToolDispatchStatus.EXECUTED -> detail
    ToolDispatchStatus.EXECUTED_SCREEN_CHANGED -> "Action may have completed, but the screen changed during verification. Read the current screen; do not repeat automatically."
    ToolDispatchStatus.DUPLICATE -> "Duplicate call id; action was not repeated."
    ToolDispatchStatus.STALE_SCREEN -> "Screen changed since the latest shared context. Read current screen; do not retry this action."
    ToolDispatchStatus.CANCELLED -> "Action was interrupted; its outcome may be uncertain. Read current screen before continuing."
    ToolDispatchStatus.REJECTED -> "Tool rejected or failed safely. Do not retry automatically."
}
