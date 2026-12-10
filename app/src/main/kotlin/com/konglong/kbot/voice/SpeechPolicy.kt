package com.konglong.kbot.voice

import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.Role

/**
 * 语音模式下，助手的哪些话值得念出来。
 *
 * bot 操作手机时每一步都会带一句旁白（「我先打开设置」），同一条消息里还夹着工具调用。
 * 这些旁白会在屏幕上显示，但不念：念出来又碎又慢，还会盖住真正的结论。
 * 只念一轮的最终回复——也就是不再带工具调用的那条助手消息。确认请求由别处单独念。
 */
object SpeechPolicy {
    /** 这条消息要念的文字；不念返回 null。 */
    fun spokenText(message: ChatMessage): String? {
        if (message.role != Role.ASSISTANT) return null
        if (message.toolUses.isNotEmpty()) return null
        return message.text.takeIf { it.isNotBlank() }
    }
}
