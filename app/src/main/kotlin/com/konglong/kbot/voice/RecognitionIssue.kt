package com.konglong.kbot.voice

/** 系统识别器报错的归类，界面和重试策略都按这个走。 */
enum class RecognitionIssue {
    /** 没听到话或没听清：正常情况，不算错。 */
    NO_SPEECH,
    PERMISSION,
    NETWORK,
    /** 本地没有这门语言的离线识别包。 */
    LANGUAGE,
    BUSY,
    AUDIO,
    OTHER;

    /** 开着「优先离线」失败时，换成联网识别再试一次有没有意义。 */
    val worthOnlineRetry: Boolean get() = this == LANGUAGE || this == NETWORK || this == OTHER

    companion object {
        /** [code] 是 `SpeechRecognizer.ERROR_*`。这里直接写数值，方便在电脑上测。 */
        fun fromCode(code: Int): RecognitionIssue = when (code) {
            6, 7 -> NO_SPEECH // SPEECH_TIMEOUT, NO_MATCH
            9 -> PERMISSION // INSUFFICIENT_PERMISSIONS
            1, 2, 4, 11 -> NETWORK // NETWORK_TIMEOUT, NETWORK, SERVER, SERVER_DISCONNECTED
            12, 13, 14 -> LANGUAGE // LANGUAGE_NOT_SUPPORTED, LANGUAGE_UNAVAILABLE, CANNOT_CHECK_SUPPORT
            8, 10 -> BUSY // RECOGNIZER_BUSY, TOO_MANY_REQUESTS
            3 -> AUDIO
            else -> OTHER
        }
    }
}
