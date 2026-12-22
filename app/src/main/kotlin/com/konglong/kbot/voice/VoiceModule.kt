package com.konglong.kbot.voice

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.konglong.kbot.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

/** 语音识别的状态。 */
sealed interface ListenState {
    data object Idle : ListenState
    data object Listening : ListenState
    /** 识别中途的文字。 */
    data class Partial(val text: String) : ListenState
    data class Error(val message: String) : ListenState
}

/**
 * 语音能力：用系统的语音识别把话变成文字，用系统的文字转语音把回复念出来。W10 实现。构造函数和公开方法签名不要改。
 *
 * 识别器和朗读引擎都要在主线程上创建和调用，这里统一切到主线程；识别器每次听一句就新建、用完销毁，
 * 朗读引擎懒创建，界面离开时 [release]。
 */
class VoiceModule(context: Context) : LocalSpeech {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _listenState = MutableStateFlow<ListenState>(ListenState.Idle)
    override val listenState: StateFlow<ListenState> = _listenState.asStateFlow()

    private val _speaking = MutableStateFlow(false)
    override val speaking: StateFlow<Boolean> = _speaking.asStateFlow()

    private val listenLock = Mutex()
    private val speakLock = Mutex()

    // ---------- 识别 ----------

    override fun recognitionAvailable(): Boolean =
        SpeechRecognizer.isRecognitionAvailable(appContext) || onDeviceAvailable()

    override fun onDeviceAvailable() =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)

    // 连接耳机不代表它正在输出。只接受与朗读使用相同音频属性的单一有线路由。
    override fun wiredOutput(): Boolean {
        return try {
            val audio = appContext.getSystemService(AudioManager::class.java)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
            when (audio.getAudioDevicesForAttributes(speechAttributes).singleOrNull()?.type) {
                AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_USB_HEADSET -> true
                else -> false
            }
        } catch (_: RuntimeException) {
            false
        }
    }

    private sealed interface Heard {
        data class Text(val text: String) : Heard
        data class Failed(val issue: RecognitionIssue) : Heard
    }

    override suspend fun listenOnce() = listen(null)

    override suspend fun listenLocal(onSpeech: () -> Unit) = listen(onSpeech)

    private suspend fun listen(local: (() -> Unit)?): String? = listenLock.withLock {
        withContext(Dispatchers.Main.immediate) {
            if (if (local != null) !onDeviceAvailable() else !recognitionAvailable()) {
                _listenState.value = ListenState.Error(appContext.getString(R.string.voice_err_unavailable))
                return@withContext null
            }
            try {
                _listenState.value = ListenState.Listening
                var heard = recognize(preferOffline = true, local = local)
                if (local == null && heard is Heard.Failed && heard.issue.worthOnlineRetry) heard = recognize(preferOffline = false)
                when (heard) {
                    is Heard.Text -> { _listenState.value = ListenState.Idle; heard.text }
                    is Heard.Failed -> {
                        _listenState.value =
                            if (heard.issue == RecognitionIssue.NO_SPEECH) ListenState.Idle
                            else ListenState.Error(appContext.getString(messageOf(heard.issue)))
                        null
                    }
                }
            } finally {
                // 被取消时也回到空闲，别让界面卡在「在听」
                if (_listenState.value is ListenState.Listening || _listenState.value is ListenState.Partial) {
                    _listenState.value = ListenState.Idle
                }
            }
        }
    }

    private fun messageOf(issue: RecognitionIssue): Int = when (issue) {
        RecognitionIssue.PERMISSION -> R.string.voice_err_permission
        RecognitionIssue.NETWORK -> R.string.voice_err_network
        RecognitionIssue.LANGUAGE -> R.string.voice_err_language
        RecognitionIssue.BUSY -> R.string.voice_err_busy
        RecognitionIssue.AUDIO -> R.string.voice_err_audio
        else -> R.string.voice_err_other
    }

    /** 在主线程跑一次识别。协程取消时恢复点的 finally 同样在主线程，直接销毁识别器即可。 */
    private suspend fun recognize(preferOffline: Boolean, local: (() -> Unit)? = null): Heard {
        val recognizer = if (local == null && SpeechRecognizer.isRecognitionAvailable(appContext)) {
            SpeechRecognizer.createSpeechRecognizer(appContext)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && onDeviceAvailable()) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
        } else {
            return Heard.Failed(RecognitionIssue.OTHER)
        }
        try {
            return suspendCancellableCoroutine { cont ->
                recognizer.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() { if (cont.isActive) local?.invoke() }
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}

                    override fun onPartialResults(partialResults: Bundle?) {
                        if (!cont.isActive) return
                        val text = best(partialResults) ?: return
                        local?.invoke()
                        _listenState.value = ListenState.Partial(text)
                    }

                    override fun onResults(results: Bundle?) {
                        val text = best(results)
                        val outcome = if (text.isNullOrBlank()) Heard.Failed(RecognitionIssue.NO_SPEECH) else Heard.Text(text)
                        if (cont.isActive) cont.resume(outcome)
                    }

                    override fun onError(error: Int) {
                        if (cont.isActive) cont.resume(Heard.Failed(RecognitionIssue.fromCode(error)))
                    }
                })
                recognizer.startListening(recognizerIntent(preferOffline))
            }
        } finally {
            recognizer.destroy()
        }
    }

    private fun best(bundle: Bundle?): String? =
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }

    private fun recognizerIntent(preferOffline: Boolean) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, LANGUAGE_TAG)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, preferOffline)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
    }

    // ---------- 朗读 ----------

    // 以下三个字段只在主线程读写
    private var tts: TextToSpeech? = null
    private var ttsInit: CompletableDeferred<Boolean>? = null
    private var utteranceDone: CompletableDeferred<Unit>? = null
    private var firstUtteranceId: String? = null
    private var lastUtteranceId: String? = null
    private var utteranceCounter = 0

    /** 懒创建朗读引擎；初始化失败或没有中文语音返回 null（下次调用会重试）。 */
    private suspend fun ttsEngine(): TextToSpeech? = withContext(Dispatchers.Main.immediate) {
        val ready = ttsInit ?: CompletableDeferred<Boolean>().also { init ->
            ttsInit = init
            tts = TextToSpeech(appContext) { status ->
                if (ttsInit !== init) return@TextToSpeech
                val engine = tts
                val ok = status == TextToSpeech.SUCCESS && engine != null && configure(engine)
                if (!ok) {
                    engine?.shutdown()
                    tts = null
                    ttsInit = null
                }
                init.complete(ok)
            }
        }
        if (ready.await()) tts else null
    }

    private fun configure(engine: TextToSpeech): Boolean {
        val result = engine.setLanguage(Locale.SIMPLIFIED_CHINESE)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) return false
        engine.setAudioAttributes(speechAttributes)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = runOnMain {
                if (utteranceId != null && utteranceId == firstUtteranceId && utteranceDone?.isActive == true) {
                    _speaking.value = true
                }
            }
            override fun onDone(utteranceId: String?) = finished(utteranceId)

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = failed(utteranceId)
            override fun onError(utteranceId: String?, errorCode: Int) = failed(utteranceId)
            override fun onStop(utteranceId: String?, interrupted: Boolean) = finished(utteranceId)
        })
        return true
    }

    /** 回调来自引擎的线程，切回主线程再判断是不是最后一段。 */
    private fun failed(id: String?) = runOnMain {
        if (id?.startsWith("kbot-$utteranceCounter-") == true) {
            tts?.stop()
            utteranceDone?.completeExceptionally(IllegalStateException("TTS failed"))
        }
    }

    private fun finished(utteranceId: String?) {
        runOnMain { if (utteranceId != null && utteranceId == lastUtteranceId) utteranceDone?.complete(Unit) }
    }

    override suspend fun speak(text: String) {
        val chunks = SpeechText.prepare(text)
        if (chunks.isEmpty()) return
        speakLock.withLock {
            val engine = withTimeoutOrNull(INIT_MS) { ttsEngine() } ?: error("TTS unavailable")
            withContext(Dispatchers.Main.immediate) {
                val done = CompletableDeferred<Unit>()
                val token = ++utteranceCounter
                utteranceDone = done
                lastUtteranceId = "kbot-$token-${chunks.lastIndex}"
                firstUtteranceId = "kbot-$token-0"
                try {
                    chunks.forEachIndexed { i, chunk ->
                        val mode = if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                        if (engine.speak(chunk, mode, null, "kbot-$token-$i") == TextToSpeech.ERROR) error("TTS enqueue failed")
                    }
                    // 引擎假死时不会回调，给个够长的上限，免得界面永远停在「在说」
                    val budget = SPEAK_BASE_MILLIS + chunks.sumOf { it.length } * SPEAK_PER_CHAR_MILLIS
                    withTimeoutOrNull(budget) { done.await() } ?: error("TTS timeout")
                } finally {
                    if (!done.isCompleted) engine.stop()
                    firstUtteranceId = null
                    lastUtteranceId = null
                    utteranceDone = null
                    _speaking.value = false
                }
            }
        }
    }

    override fun stopSpeaking() = runOnMain {
        tts?.stop()
        utteranceDone?.complete(Unit)
    }

    override fun release() = runOnMain {
        tts?.stop()
        tts?.shutdown()
        tts = null
        ttsInit?.complete(false)
        ttsInit = null
        utteranceDone?.complete(Unit)
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    private companion object {
        val speechAttributes by lazy {
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        }
        const val LANGUAGE_TAG = "zh-CN"
        const val INIT_MS = 8_000L
        const val SPEAK_BASE_MILLIS = 20_000L
        const val SPEAK_PER_CHAR_MILLIS = 600L
    }
}
