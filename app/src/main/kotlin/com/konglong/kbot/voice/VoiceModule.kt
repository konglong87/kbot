package com.konglong.kbot.voice

import android.content.Context
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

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
 */
class VoiceModule(context: Context) {
    private val appContext = context.applicationContext

    val listenState: StateFlow<ListenState> = MutableStateFlow(ListenState.Idle)
    val speaking: StateFlow<Boolean> = MutableStateFlow(false)

    /** 听一句话，返回识别出的文字；没听清或被取消返回 null。 */
    suspend fun listenOnce(): String? = null

    /** 念出一段文字（会先去掉 Markdown 记号），念完才返回；协程取消时立刻停下。 */
    suspend fun speak(text: String) {}

    fun stopSpeaking() {}

    /** 系统有没有可用的语音识别。 */
    fun recognitionAvailable(): Boolean = false
}
