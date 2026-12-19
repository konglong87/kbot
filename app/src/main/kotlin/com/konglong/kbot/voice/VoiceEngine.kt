package com.konglong.kbot.voice

import kotlinx.coroutines.flow.StateFlow

/** 语音能力的抽象，界面逻辑只依赖它，测试里用假实现替换系统的识别和朗读。 */
interface VoiceEngine {
    val listenState: StateFlow<ListenState>
    val speaking: StateFlow<Boolean>

    /** 听一句话，返回识别出的文字；没听清、出错或被取消返回 null（出错时 [listenState] 会是 Error）。 */
    suspend fun listenOnce(): String?

    /** 念出一段文字，念完才返回；协程取消时立刻停下。 */
    suspend fun speak(text: String)

    fun stopSpeaking()

    fun recognitionAvailable(): Boolean

    /** 释放朗读引擎占用的资源，下次 [speak] 时会重新创建。 */
    fun release()
}

/** 只有保证端侧识别的引擎才能参与朗读期间的插话监听。 */
interface LocalSpeech : VoiceEngine {
    fun onDeviceAvailable(): Boolean
    fun wiredOutput(): Boolean
    suspend fun listenLocal(onSpeech: () -> Unit): String?
}
