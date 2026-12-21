package com.konglong.kbot.live

import com.konglong.kbot.core.confirm.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/** Exactly one on-screen decision; late clicks cannot approve a subsequent proposal. */
internal class CloudConfirmation : ConfirmationGate {
    private val current = MutableStateFlow<ConfirmationRequest?>(null)
    val pending = current.asStateFlow()
    private var waiting: CompletableDeferred<ConfirmationDecision>? = null

    override suspend fun ask(request: ConfirmationRequest): ConfirmationDecision {
        val decision = CompletableDeferred<ConfirmationDecision>()
        synchronized(this) {
            if (waiting != null) return ConfirmationDecision.DENIED
            waiting = decision
            current.value = request
        }
        return try {
            withTimeoutOrNull(TIMEOUT_MS) { decision.await() } ?: ConfirmationDecision.DENIED
        } finally {
            synchronized(this) {
                if (waiting === decision) {
                    waiting = null
                    current.value = null
                }
            }
        }
    }

    @Synchronized fun resolve(id: String, approved: Boolean) {
        if (current.value?.id != id) return
        waiting?.complete(if (approved) ConfirmationDecision.APPROVED else ConfirmationDecision.DENIED)
    }
    @Synchronized fun deny() { waiting?.complete(ConfirmationDecision.DENIED) }
    private companion object { const val TIMEOUT_MS = 45_000L }
}
