package com.konglong.kbot.live

import com.konglong.kbot.core.realtime.*
import com.konglong.kbot.core.screen.ScreenSnapshot
import com.konglong.kbot.core.screen.Screenshot
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.StateFlow

/**
 * 共享屏幕期间，把界面摘要和画面发给模型。
 * 摘要合并着发：页面一直在动也会按节奏更新，内容没变就不重发。
 * 画面更严格：截屏前后都要确认屏幕没变、上面没盖着通知之类的东西，有一点不确定就不发。
 */
internal class ScreenStream(
    private val changes: StateFlow<Long>,
    private val connected: () -> Boolean,
    private val read: suspend () -> ScreenSnapshot,
    private val shoot: suspend () -> Screenshot?,
    private val surface: ShareSurface,
    private val consent: ScreenShareConsent,
    private val seen: SeenScreen,
    private val clock: () -> Long,
    private val trace: (String) -> Unit,
) {
    private val projector = ScreenContextProjector()
    private val limiter = VisualFrameGate()
    private val sampler = AdaptiveVisualSamplingPolicy()

    suspend fun run(transport: RealtimeCallSession): Unit = coroutineScope {
        var lastCaptureAt = Long.MIN_VALUE
        var lastSent: String? = null
        var frame: Job? = null
        changes.collect {
            if (!connected()) throw CallFailure(CallIssue.PROTOCOL)
            delay(DEBOUNCE_MS)
            frame?.cancelAndJoin()
            val revision = changes.value
            val snapshot = try {
                read()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                trace("screen=unavailable type=${e.javaClass.simpleName}")
                null
            }
            val page = snapshot?.let { projector.project(revision, it, consent) }
            val safe = snapshot?.let { projector.sanitizeForTools(it, consent) }
            if (page == null || !surface.canOperate(page.packageName)) {
                transport.invalidateScreen()
                lastSent = null
                trace("screen=blocked revision=$revision")
                return@collect
            }
            if (page.digest != lastSent) {
                // 有密码框的页面只告诉模型有这么一页，不登记成可操作
                safe?.let { seen.offer(revision, it) }
                transport.sendScreenContext(revision, "app=${page.packageName} revision=$revision\n${page.content}")
                lastSent = page.digest
                trace("screen=context revision=$revision chars=${page.content.length}")
            }
            if (!projector.allowsVisualFrame(snapshot, consent)) return@collect
            fun still() = consent.permitsCapture() && connected() && changes.value == revision && surface.canFrame(page.packageName)
            frame = launch {
                if (lastCaptureAt != Long.MIN_VALUE) delay((lastCaptureAt + MIN_INTERVAL_MS - clock()).coerceAtLeast(0))
                if (!still() || !sampler.shouldSend(revision, clock())) return@launch
                lastCaptureAt = clock()
                val shot = try {
                    shoot()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    trace("screen=frame_failed type=${e.javaClass.simpleName}")
                    null
                }
                if (shot == null) { sampler.markFailure(); return@launch }
                if (still() && shot.mediaType == "image/jpeg" && limiter.accept(shot.bytes, lastCaptureAt)) {
                    transport.sendVisualFrame(shot.bytes)
                    sampler.markSent(revision, lastCaptureAt)
                    trace("screen=frame revision=$revision bytes=${shot.bytes.size}")
                }
            }
        }
    }

    private companion object {
        const val DEBOUNCE_MS = 350L
        const val MIN_INTERVAL_MS = 1_000L
    }
}
