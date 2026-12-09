package com.konglong.kbot.core.confirm

/** 敏感操作的种类，决定提示文案和图标。 */
enum class SensitiveKind { PAYMENT, SEND_MESSAGE, DELETE, PERMISSION, ACCOUNT, OTHER }

data class ConfirmationRequest(
    val id: String,
    val sessionId: String,
    val kind: SensitiveKind,
    /** 给用户看的一句话，例如「要在微信里给张三发送：明天见」。 */
    val summary: String,
)

enum class ConfirmationDecision { APPROVED, DENIED }

/**
 * 敏感操作前问用户。调用方挂起直到用户回答；期间 session 处于 AWAITING_CONFIRMATION。
 * 协程被取消（用户点停止）时抛 CancellationException。
 */
fun interface ConfirmationGate {
    suspend fun ask(request: ConfirmationRequest): ConfirmationDecision
}
