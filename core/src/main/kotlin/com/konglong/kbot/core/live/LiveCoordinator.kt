package com.konglong.kbot.core.live

import com.konglong.kbot.core.screen.Bounds
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 只保存一次定位需要的信息，不保留屏幕内容。 */
data class SwitchAnchor(val bounds: Bounds, val identity: String, val enabled: Boolean)

interface LiveTarget {
    suspend fun locate(): SwitchAnchor?
    /** 派发前必须复核 anchor、调用 beforeDispatch；不支持的动作直接失败。 */
    suspend fun change(anchor: SwitchAnchor, beforeDispatch: () -> Unit): Boolean
}

enum class LivePhase { READY, LOCATING, GUIDING, PENDING, VERIFYING, DONE, STOPPED, FAILED }

data class LiveState(
    val phase: LivePhase = LivePhase.READY,
    val reply: String = "试试问我：深色主题在哪？",
    val mark: Bounds? = null,
    val enabled: Boolean? = null,
) {
    val busy get() = phase in setOf(LivePhase.LOCATING, LivePhase.PENDING, LivePhase.VERIFYING)
}

/** 单线程（应用主线程）串行处理事件。旧任务必须完全收尾，才能开始下一次读写。 */
class LiveCoordinator(
    private val scope: CoroutineScope,
    private val target: LiveTarget,
    private val clock: () -> Long,
    private val trace: (String) -> Unit = {},
    private val screen: ScreenContextEngine? = null,
) {
    private val current = MutableStateFlow(LiveState())
    val state = current.asStateFlow()
    private var anchor: SwitchAnchor? = null
    private var expires = 0L
    private var work: Job? = null
    private var generation = 0L
    private var dispatched = false
    private var startedAt = clock()
    private var dispatchAt: Long? = null

    fun accept(intent: LiveIntent) {
        trace("intent=${intent.javaClass.simpleName}")
        if (intent == LiveIntent.Stop) return stop()
        if (intent == LiveIntent.Status && current.value.busy) return
        if (dispatched) return stop()
        startedAt = clock()
        dispatchAt = null
        val previous = work
        val id = ++generation
        previous?.cancel()
        if (intent == LiveIntent.Unknown) return fail("没听懂。试试说「深色主题在哪」或「停」。")
        publish(LivePhase.LOCATING, "正在定位深色主题…")
        work = scope.launch {
            previous?.join()
            try {
                withTimeout(TURN_TIMEOUT_MS) { runTurn(intent, id) }
                if (id == generation && current.value.phase == LivePhase.GUIDING) followGuide(id)
            } catch (e: TimeoutCancellationException) {
                if (id == generation) unavailable()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                trace("fault=${e.javaClass.simpleName}")
                if (id == generation) unavailable()
            } finally {
                if (id == generation) dispatched = false
            }
        }
    }

    private suspend fun runTurn(intent: LiveIntent, id: Long) {
        val found = target.locate()
        checkCurrent(id)
        if (found == null) return fail("没找到唯一的深色主题开关。请在「显示」页露出开关再试。")
        if (intent !is LiveIntent.Set) {
            remember(found)
            val status = if (found.enabled) "开启" else "关闭"
            publish(LivePhase.GUIDING, "在这里，目前是${status}的。", found.bounds, found.enabled)
            return
        }
        if (intent.needsAnchor && (anchor != found || clock() >= expires)) {
            return fail("指的位置已失效。请再问一次「深色主题在哪」。")
        }
        val result = if (intent.enabled) "开启" else "关闭"
        if (found.enabled == intent.enabled) return done(found, "已经${result}，不用再点。")
        publish(LivePhase.PENDING, "准备${result}，点停止可取消。", found.bounds, found.enabled)
        delay(GRACE_MS)
        checkCurrent(id)
        val accepted = target.change(found) {
            if (id != generation || dispatched) error("invalid dispatch")
            dispatched = true
            dispatchAt = clock()
            publish(LivePhase.VERIFYING, "正在核实开关状态…")
        }
        checkCurrent(id)
        if (!dispatched) return fail("界面已变化或操作受限，没有点击。请重新定位。")
        val after = target.locate()
        checkCurrent(id)
        if (accepted && after?.identity == found.identity && after.enabled == intent.enabled) {
            done(after, "已核实，深色主题已${result}。")
        } else unavailable()
    }

    /** 只跟随用户刚刚询问的开关。观察不延长代词有效期，也不触发语音或操作。 */
    private suspend fun followGuide(id: Long) = coroutineScope {
        val original = checkNotNull(anchor)
        launch {
            delay(MARK_MS)
            checkCurrent(id)
            current.value = current.value.copy(mark = null)
        }
        if (screen == null) return@coroutineScope
        val hideAt = clock() + MARK_MS
        withTimeoutOrNull(ANCHOR_MS) {
            screen.follow(target::locate) { version, sample ->
                if (id != generation) return@follow
                val next = sample?.takeIf { it.identity == original.identity }
                if (next == anchor) return@follow
                anchor = next
                val reply = when (next?.enabled) {
                    null -> "开关不在视野内，滚回后自动定位。"
                    true -> "深色主题已开启。"
                    false -> "深色主题已关闭。"
                }
                trace("screen=changed revision=$version visible=${next != null}")
                current.value = LiveState(LivePhase.GUIDING, reply, next?.bounds?.takeIf { clock() < hideAt }, next?.enabled)
            }
        }
        checkCurrent(id)
        anchor = null
        current.value = LiveState(reply = "跟随已结束，点「指给我」重新定位。")
    }

    private suspend fun checkCurrent(id: Long) {
        currentCoroutineContext().ensureActive()
        if (id != generation) throw CancellationException("stale turn")
    }

    fun stop() {
        generation++
        work?.cancel()
        anchor = null
        publish(LivePhase.STOPPED, if (dispatched) "已停止，点击可能已经发生，请核实。" else "已停止，没有继续操作。")
        dispatched = false
    }

    private fun remember(value: SwitchAnchor) {
        anchor = value
        expires = clock() + ANCHOR_MS
    }

    private fun done(value: SwitchAnchor, text: String) {
        remember(value)
        publish(LivePhase.DONE, text, enabled = value.enabled)
    }

    private fun unavailable() = fail(if (dispatched) "未能核实结果，请检查开关。" else "暂时无法读屏，请回到显示设置再试。")

    private fun fail(text: String) {
        anchor = null
        publish(LivePhase.FAILED, text)
    }

    private fun publish(phase: LivePhase, text: String, mark: Bounds? = null, enabled: Boolean? = null) {
        val now = clock()
        val verify = dispatchAt?.let { " dispatchMs=${now - it}" }.orEmpty()
        trace("turn=$generation phase=$phase elapsedMs=${now - startedAt}$verify")
        current.value = LiveState(phase, text, mark, enabled)
    }

    companion object {
        const val GRACE_MS = 2_500L
        const val MARK_MS = 6_000L
        const val ANCHOR_MS = 30_000L
        private const val TURN_TIMEOUT_MS = 15_000L
    }
}
