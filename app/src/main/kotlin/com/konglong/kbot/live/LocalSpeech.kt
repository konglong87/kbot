package com.konglong.kbot.live

import com.konglong.kbot.voice.LocalSpeech
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.selects.select

enum class VoiceMode { SYSTEM, LOCAL, HEADSET }

/** 一次朗读只打开一次临时监听。没有人声则随朗读收尾，防止演变成后台常听。 */
internal class BargeIn(private val clock: () -> Long, private val trace: (String) -> Unit) {
    private val open = MutableStateFlow(false)
    val active: StateFlow<Boolean> = open

    suspend fun speak(engine: LocalSpeech, reply: String, onInterrupt: () -> Unit = {}): String? = coroutineScope {
        if (!engine.wiredOutput()) {
            engine.speak(reply)
            return@coroutineScope null
        }
        val playback = launch { engine.speak(reply) }
        var started = false
        val mic = async {
            try {
                engine.speaking.first { it }
                if (!playback.isActive || !engine.speaking.value || !engine.wiredOutput()) return@async null
                trace("barge=open")
                withTimeoutOrNull(WINDOW_MS) {
                    open.value = true
                    engine.listenLocal {
                        if (!started && isActive && playback.isActive && engine.speaking.value && engine.wiredOutput()) {
                            val at = clock()
                            started = true
                            onInterrupt()
                            engine.stopSpeaking()
                            playback.cancel()
                            trace("barge=stop_requested callbackMs=${clock() - at}")
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                trace("barge=unavailable type=${e.javaClass.simpleName}")
                null
            } finally {
                if (open.value) trace("barge=closed interrupted=$started")
                open.value = false
            }
        }
        val route = launch {
            while (isActive) {
                delay(ROUTE_POLL_MS)
                if (!engine.wiredOutput()) {
                    trace("barge=route_lost")
                    mic.cancel()
                    break
                }
            }
        }
        try {
            select<Unit> {
                playback.onJoin { if (!started) mic.cancel() }
                mic.onJoin { }
            }
            if (!started || mic.isCancelled) return@coroutineScope null
            val heard = try { mic.await() } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                null
            }
            heard?.takeIf { engine.wiredOutput() }
        } finally {
            route.cancel()
            mic.cancelAndJoin()
            playback.join()
        }
    }

    private companion object {
        const val WINDOW_MS = 8_000L
        const val ROUTE_POLL_MS = 100L
    }
}
