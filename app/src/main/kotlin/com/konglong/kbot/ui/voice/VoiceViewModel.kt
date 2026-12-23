package com.konglong.kbot.ui.voice

import com.konglong.kbot.live.BargeIn
import com.konglong.kbot.voice.LocalSpeech
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.confirm.ConfirmationDecision
import com.konglong.kbot.core.confirm.ConfirmationRequest
import com.konglong.kbot.core.event.EventBus
import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.event.forSession
import com.konglong.kbot.core.model.Role
import com.konglong.kbot.core.repo.BotRepository
import com.konglong.kbot.core.repo.SessionRepository
import com.konglong.kbot.core.session.Session
import com.konglong.kbot.core.session.SessionRuntime
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.core.session.UserTurn
import com.konglong.kbot.core.session.isActive
import com.konglong.kbot.voice.ConfirmReply
import com.konglong.kbot.voice.ConfirmReplyParser
import com.konglong.kbot.voice.ListenState
import com.konglong.kbot.voice.SpeechPolicy
import com.konglong.kbot.voice.StreamingSpeechBuffer
import com.konglong.kbot.voice.TapAction
import com.konglong.kbot.voice.VoiceEngine
import com.konglong.kbot.voice.VoiceFlow
import com.konglong.kbot.voice.VoicePhase
import com.konglong.kbot.voice.VoiceSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 语音模式里需要念出来的固定句子，由界面按资源文案提供，ViewModel 本身不碰 Context。 */
class VoiceTexts(
    /** 要用户确认时念的话，参数是确认请求里的说明。 */
    val confirmPrompt: (summary: String) -> String,
    /** 运行失败时念的话，参数是失败原因（可能为空）。 */
    val failed: (reason: String?) -> String,
)

enum class VoiceNotice { BUSY, SEND_FAILED, TTS_FAILED, TRUNCATED }

data class VoiceUiState(
    val phase: VoicePhase = VoicePhase.READY,
    val loading: Boolean = true,
    val localOnly: Boolean = false,
    val quick: Boolean = false,
    val bargeEnabled: Boolean = false,
    val session: Session? = null,
    val bot: BotConfig? = null,
    /** 正在识别的半句话。 */
    val partial: String = "",
    /** 最近一句用户说的话。 */
    val heard: String = "",
    /** bot 这一轮的回复（流式时边来边更新）。 */
    val reply: String = "",
    val step: Int? = null,
    val maxSteps: Int? = null,
    val stepNote: String? = null,
    val confirmation: ConfirmationRequest? = null,
    /** 识别器报的错误，说明给用户看。 */
    val listenError: String? = null,
    val notice: VoiceNotice? = null,
) {
    val active: Boolean get() = session?.state?.isActive == true
}

/**
 * 全屏语音对话的逻辑：听 → 发给 session → 念 bot 的回复 → 再听，形成免提来回。
 *
 * 循环只在页面挂着的时候跑（[attach] / [detach]），页面离开就停；session 本身由运行时管，不受影响。
 */
class VoiceViewModel(
    private val sessionId: String,
    private val engine: VoiceEngine,
    private val sessions: SessionRepository,
    private val bots: BotRepository,
    private val events: EventBus,
    private val runtime: SessionRuntime,
    private val texts: VoiceTexts,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val trace: (String) -> Unit = {},
) : ViewModel() {

    private data class Local(
        val micGranted: Boolean = false,
        val localOnly: Boolean = false,
        val quick: Boolean = false,
        val bargeEnabled: Boolean = false,
        val paused: Boolean = false,
        val foreground: Boolean = true,
        val listening: Boolean = false,
        val turnPending: Boolean = false,
        val partial: String = "",
        val heard: String = "",
        val reply: String = "",
        val step: Int? = null,
        val maxSteps: Int? = null,
        val stepNote: String? = null,
        val confirmation: ConfirmationRequest? = null,
        val listenError: String? = null,
        val notice: VoiceNotice? = null,
    )

    private val device = engine as? LocalSpeech
    private val local = MutableStateFlow(Local(localOnly = device?.onDeviceAvailable() == true))
    private val barge = BargeIn(clock, trace)
    private var startedAt: Long? = null
    private var firstText = false
    private var firstVoice = false
    private var muted = false
    private var lastFinal: String? = null
    private var playing: Job? = null
    private var generation = 0L

    /** 还没念完的段数（含正在念的）。 */
    private val queued = MutableStateFlow(0)
    private data class Segment(val text: String, val generation: Long)
    private val speechQueue = Channel<Segment>(MAX_QUEUED_SEGMENTS)
    private val streamingSpeech = StreamingSpeechBuffer()
    private val available = MutableStateFlow(recognitionAvailable())

    private val sessionFlow = sessions.observe(sessionId)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val botFlow = sessionFlow.map { it?.botId }.distinctUntilChanged()
        .flatMapLatest { id -> if (id == null) flowOf(null) else bots.observe(id) }

    private val snapshot: StateFlow<VoiceSnapshot> = combine(sessionFlow, local, queued, available) { session, l, q, avail ->
        VoiceSnapshot(
            recognitionAvailable = avail,
            micGranted = l.micGranted,
            paused = l.paused,
            foreground = l.foreground,
            listening = l.listening,
            speaking = q > 0,
            sessionState = session?.state,
            turnPending = l.turnPending,
            confirming = l.confirmation != null,
            working = l.step != null,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, VoiceSnapshot())

    val state: StateFlow<VoiceUiState> = combine(snapshot, sessionFlow, botFlow, local, engine.listenState) { snap, session, bot, l, listen ->
        VoiceUiState(
            phase = VoiceFlow.phase(snap),
            loading = false,
            localOnly = l.localOnly, quick = l.quick, bargeEnabled = l.bargeEnabled,
            session = session,
            bot = bot,
            partial = (listen as? ListenState.Partial)?.text.orEmpty().takeIf { l.listening }.orEmpty(),
            heard = l.heard,
            reply = l.reply,
            step = l.step.takeIf { session?.state?.isActive == true },
            maxSteps = l.maxSteps,
            stepNote = l.stepNote.takeIf { session?.state?.isActive == true },
            confirmation = l.confirmation,
            listenError = l.listenError,
            notice = l.notice,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), VoiceUiState())

    private var job: Job? = null

    /** 页面出现时调用，开始收事件、念回复、听用户说话。重复调用无副作用。 */
    fun attach() {
        if (job?.isActive == true) return
        available.value = recognitionAvailable()
        job = viewModelScope.launch {
            launch { collectEvents() }
            launch { speakerLoop() }
            launch {
                engine.speaking.collect { speaking ->
                    if (speaking && !firstVoice && startedAt != null && local.value.confirmation == null) {
                        firstVoice = true
                        metric("tts_start")
                    }
                }
            }
            launch { listenLoop() }
            launch { confirmLoop() }
            launch { failureLoop() }
        }
    }

    /** 页面离开时调用：停掉所有循环，并让正在念的话立刻停下。 */
    fun detach() {
        job?.cancel()
        job = null
        cancelAudio()
        engine.release()
        local.update { it.copy(listening = false, partial = "", turnPending = false, confirmation = null) }
    }

    override fun onCleared() {
        engine.stopSpeaking()
        engine.release()
    }

    private fun metric(stage: String) {
        startedAt?.let { trace("voice=$stage elapsedMs=${clock() - it}") }
    }

    private fun recognitionAvailable() = if (local.value.localOnly) device?.onDeviceAvailable() == true else engine.recognitionAvailable()

    fun selectLocal(enabled: Boolean) {
        if (local.value.confirmation != null || queued.value > 0) return
        local.update { it.copy(localOnly = enabled, paused = false, listenError = null, bargeEnabled = false) }
        available.value = recognitionAvailable()
        trace("voice=mode local=$enabled available=${available.value}")
    }

    fun toggleQuick() = local.update { it.copy(quick = !it.quick) }
    fun toggleBarge() = local.update { it.copy(bargeEnabled = it.localOnly && !it.bargeEnabled) }
    fun setMicPermission(granted: Boolean) {
        local.update { it.copy(micGranted = granted) }
        if (!granted && queued.value > 0) interruptSpeech()
    }
    fun setForeground(foreground: Boolean) {
        local.update { it.copy(foreground = foreground) }
        if (!foreground) interruptSpeech()
    }
    fun dismissNotice() = local.update { it.copy(notice = null) }

    // ---------- 用户操作 ----------

    /** 点大头像：按当前阶段决定是打断朗读、暂停、继续还是停止运行。 */
    fun onAvatarTap(): TapAction {
        val action = VoiceFlow.onTap(VoiceFlow.phase(snapshot.value))
        when (action) {
            TapAction.INTERRUPT_SPEECH -> interruptSpeech()
            TapAction.PAUSE -> local.update { it.copy(paused = true) }
            TapAction.RESUME -> local.update { it.copy(paused = false, listenError = null) }
            TapAction.STOP_RUN -> stop()
            TapAction.REQUEST_PERMISSION, TapAction.NONE -> Unit
        }
        return action
    }

    fun stop() {
        interruptSpeech()
        runtime.stop(sessionId)
    }

    fun interruptSpeech() {
        muted = true
        cancelAudio()
    }

    fun resolveConfirmation(approved: Boolean) {
        val request = local.value.confirmation ?: return
        local.update { it.copy(confirmation = null) }
        cancelAudio()
        muted = false
        runtime.resolveConfirmation(request.id, if (approved) ConfirmationDecision.APPROVED else ConfirmationDecision.DENIED)
    }

    // ---------- 事件：流式文字、进度、确认、助手消息 ----------

    private suspend fun collectEvents() {
        events.forSession(sessionId).collect { event ->
            when (event) {
                is KbotEvent.TextDelta -> {
                    local.update { it.copy(reply = it.reply + event.text) }
                    if (!firstText) { firstText = true; metric("first_text") }
                    if (event.speechSafe && !muted && local.value.confirmation == null) {
                        streamingSpeech.append(event.text).forEach(::say)
                    }
                }
                is KbotEvent.MessageAppended -> when (event.message.role) {
                    Role.ASSISTANT -> {
                        val text = event.message.text
                        val streamed = local.value.reply
                        if (text.isNotBlank()) local.update { it.copy(reply = text) }
                        SpeechPolicy.spokenText(event.message)?.let { final ->
                            if (!muted && lastFinal != final && local.value.confirmation == null) {
                                metric("answer_done")
                                lastFinal = final
                                // Recover any missing tail from the durable message, never replay a spoken prefix.
                                when {
                                    streamingSpeech.consumed == 0 -> say(final)
                                    final.startsWith(streamed) -> {
                                        streamingSpeech.append(final.drop(streamed.length)).forEach(::say)
                                        streamingSpeech.flush().forEach(::say)
                                    }
                                    else -> trace("voice=stream_mismatch")
                                }
                            }
                        }
                        streamingSpeech.clear()
                    }
                    Role.USER -> if (event.message.text.isNotBlank()) resetTurn()
                }
                is KbotEvent.Progress -> local.update { it.copy(step = event.step, maxSteps = event.maxSteps, stepNote = event.note) }
                is KbotEvent.ToolStarted -> local.update { it.copy(stepNote = event.summary) }
                is KbotEvent.ConfirmationRequested -> {
                    cancelAudio()
                    local.update { it.copy(confirmation = event.request) }
                }
                is KbotEvent.ConfirmationResolved ->
                    local.update { if (it.confirmation?.id == event.requestId) it.copy(confirmation = null) else it }
                is KbotEvent.StateChanged -> local.update {
                    var next = it
                    if (!event.to.isActive) next = next.copy(step = null, stepNote = null)
                    if (event.to != SessionState.AWAITING_CONFIRMATION) next = next.copy(confirmation = null)
                    next
                }
                else -> Unit
            }
        }
    }

    // ---------- 朗读队列 ----------

    private fun resetTurn() {
        streamingSpeech.clear()
        lastFinal = null
        muted = false
        firstText = false
        firstVoice = false
    }

    private fun say(text: String) {
        if (text.isBlank() || !local.value.foreground) return
        queued.update { it + 1 }
        if (!speechQueue.trySend(Segment(text, generation)).isSuccess) {
            queued.update { it - 1 }
            muted = true
            trace("voice=queue_full limit=$MAX_QUEUED_SEGMENTS")
            local.update { it.copy(notice = VoiceNotice.TRUNCATED) }
        }
    }

    private fun cancelAudio() {
        generation++
        playing?.cancel()
        discardPending()
        engine.stopSpeaking()
    }

    private fun discardPending() {
        streamingSpeech.clear()
        while (speechQueue.tryReceive().isSuccess) queued.update { it - 1 }
    }

    private suspend fun speakerLoop() = coroutineScope {
        for (segment in speechQueue) {
            try {
                if (segment.generation != generation) continue
                val task = launch {
                    try {
                        val l = local.value
                        if (device != null && l.bargeEnabled && l.micGranted && l.foreground && l.confirmation == null) {
                            var interrupted = false
                            val heard = barge.speak(device, segment.text) {
                                interrupted = true
                                muted = true
                                runtime.stop(sessionId)
                                discardPending()
                            }
                            if (interrupted && segment.generation == generation) {
                                if (!heard.isNullOrBlank() && withTimeoutOrNull(TURN_PENDING_MILLIS) {
                                    sessionFlow.first { it?.state?.isActive != true }
                                } != null) send(heard)
                            }
                        } else engine.speak(segment.text)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        trace("voice=tts_failed type=${e.javaClass.simpleName}")
                        local.update { it.copy(notice = VoiceNotice.TTS_FAILED, paused = true) }
                        interruptSpeech()
                    }
                }
                playing = task
                task.join()
            } finally {
                playing = null
                queued.update { (it - 1).coerceAtLeast(0) }
            }
        }
    }

    // ---------- 免提循环：听一句，发出去 ----------

    private suspend fun listenLoop() {
        var silent = 0
        while (true) {
            snapshot.first { VoiceFlow.shouldListen(it) }
            // 回复可能刚好在状态变成空闲的同时到达，稍等一下再确认还是安静的
            delay(SETTLE_MILLIS)
            if (!VoiceFlow.shouldListen(snapshot.value)) continue

            val heard = listenGuarded()
            if (heard == null) {
                val error = (engine.listenState.value as? ListenState.Error)?.message
                if (error != null) {
                    // 识别器出错：停下来给用户看原因，别在原地狂转
                    local.update { it.copy(listenError = error, paused = true) }
                    silent = 0
                } else if (++silent >= MAX_SILENT_ROUNDS) {
                    local.update { it.copy(paused = true) }
                    silent = 0
                } else {
                    delay(RETRY_MILLIS)
                }
                continue
            }
            silent = 0
            send(heard)
        }
    }

    /** 听一句；中途条件变了（页面进后台、用户暂停、出现确认）就取消，返回 null。 */
    private suspend fun listenGuarded(): String? = coroutineScope {
        local.update { it.copy(listening = true, partial = "", listenError = null) }
        val localOnly = local.value.localOnly
        val listening = async { listen(localOnly) }
        val modeWatcher = launch { local.first { it.localOnly != localOnly }; listening.cancel() }
        val watcher = launch {
            snapshot.first { !VoiceFlow.shouldListen(it) }
            listening.cancel()
        }
        try {
            listening.await()
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            null
        } finally {
            watcher.cancel()
            modeWatcher.cancel()
            local.update { it.copy(listening = false, partial = "") }
        }
    }

    private suspend fun listen(localOnly: Boolean): String? = try {
        if (localOnly) device?.listenLocal {} else engine.listenOnce()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        trace("voice=listen_failed type=${e.javaClass.simpleName}")
        local.update { it.copy(paused = true) }
        null
    }

    private suspend fun send(text: String) {
        resetTurn()
        startedAt = clock()
        trace("voice=submit quick=${local.value.quick}")
        local.update { it.copy(heard = text, reply = "", step = null, stepNote = null, turnPending = true, notice = null) }
        val accepted = try {
            runtime.send(sessionId, UserTurn(text, allowTools = !local.value.quick))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            local.update { it.copy(turnPending = false, notice = VoiceNotice.SEND_FAILED) }
            return
        }
        if (!accepted) {
            local.update { it.copy(turnPending = false, notice = VoiceNotice.BUSY) }
            delay(RETRY_MILLIS)
            return
        }
        // session 状态流可能稍晚才变成「运行中」，给它一个窗口；超时就按没挡着处理
        withTimeoutOrNull(TURN_PENDING_MILLIS) { snapshot.first { it.sessionActive } }
        local.update { it.copy(turnPending = false) }
    }

    // ---------- 确认：念出来，听「同意 / 拒绝」 ----------

    private suspend fun confirmLoop() {
        local.map { state -> state.confirmation.takeIf { state.foreground && state.micGranted } }.distinctUntilChanged().collectLatest { request ->
            if (request != null) askByVoice(request)
        }
    }

    private suspend fun askByVoice(request: ConfirmationRequest) {
        repeat(MAX_CONFIRM_ASKS) {
            say(texts.confirmPrompt(request.summary))
            queued.first { it == 0 }
            val snap = snapshot.value
            if (local.value.notice == VoiceNotice.TTS_FAILED || !snap.recognitionAvailable || !snap.micGranted || !snap.foreground) return
            local.update { it.copy(listening = true, partial = "") }
            val heard = try {
                listen(local.value.localOnly)
            } finally {
                local.update { it.copy(listening = false, partial = "") }
            }
            when (ConfirmReplyParser.parse(heard)) {
                ConfirmReply.APPROVE -> return resolveConfirmation(true)
                ConfirmReply.DENY -> return resolveConfirmation(false)
                ConfirmReply.UNCLEAR -> Unit
            }
        }
    }

    // ---------- 失败时念一句 ----------

    private suspend fun failureLoop() {
        var previous: SessionState? = sessionFlow.first()?.state
        sessionFlow.collect { session ->
            val now = session?.state
            if (now == SessionState.FAILED && previous?.isActive == true) say(texts.failed(session.lastError))
            previous = now
        }
    }

    private companion object {
        const val MAX_QUEUED_SEGMENTS = 24
        const val SETTLE_MILLIS = 200L
        const val RETRY_MILLIS = 400L
        const val TURN_PENDING_MILLIS = 2_000L
        const val MAX_SILENT_ROUNDS = 3
        const val MAX_CONFIRM_ASKS = 2
    }
}
