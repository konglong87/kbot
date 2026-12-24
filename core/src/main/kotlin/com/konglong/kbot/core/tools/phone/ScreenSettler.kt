package com.konglong.kbot.core.tools.phone

import com.konglong.kbot.core.metrics.ActionProbe
import com.konglong.kbot.core.metrics.SettledBy
import com.konglong.kbot.core.metrics.steadyMillis
import com.konglong.kbot.core.screen.ScreenAction
import com.konglong.kbot.core.screen.ScreenController
import com.konglong.kbot.core.screen.ScreenSnapshot
import com.konglong.kbot.core.screen.ScreenWatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 动作之后等界面稳定，返回稳定后的一屏。
 *
 * 能收到界面事件时：内容真的变了、并且安静了一小会儿，就提前返回。只有「有动静」不够——
 * 点击的水波纹、时钟跳动都会发事件；还在加载的页面也不算好，不然模型看到半截页面，要多问一次才能继续。
 * 收不到事件、或者看不出变化时，按固定时间等，和没有事件时一样久。
 */
internal class ScreenSettler(private val config: PhoneToolConfig) {

    /** 动作之前的样子。要在派发之前记下，不然点击同步触发的事件会漏掉。 */
    class Before(val watch: ScreenWatch?, val screen: ScreenSnapshot?, val launching: Boolean) {
        val revision = watch?.changes?.value ?: 0L
        val foreground = if (launching) watch?.foreground() else null
    }

    fun before(controller: ScreenController, action: ScreenAction, screen: ScreenSnapshot?) =
        Before(controller.watch(), screen, action is ScreenAction.LaunchApp)

    suspend fun settle(controller: ScreenController, before: Before): ScreenSnapshot {
        val probe = currentCoroutineContext()[ActionProbe]
        val clock = probe?.clock ?: ::steadyMillis
        val dispatchedAt = clock()
        fun done(screen: ScreenSnapshot, by: SettledBy): ScreenSnapshot {
            probe?.settleMs = clock() - dispatchedAt
            probe?.settledBy = by
            return screen
        }

        val extra = if (before.launching) config.launchExtraMillis else 0L
        val watch = before.watch
        if (watch == null) {
            delay(extra)
            return done(fixed(controller), SettledBy.FIXED)
        }

        var sample: ScreenSnapshot? = null
        val early = withTimeoutOrNull(extra + config.settleMillis + config.stableMillis) {
            var seen = before.revision
            while (true) {
                watch.changes.first { it != seen }
                if (probe != null && probe.firstChangeMs == null) probe.firstChangeMs = clock() - dispatchedAt
                val quiet = if (before.launching) config.launchQuietMillis else config.quietMillis
                do { seen = watch.changes.value } while (withTimeoutOrNull(quiet) { watch.changes.first { it != seen } } != null)
                val now = try {
                    controller.read()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null // 切换页面的瞬间可能读不到，等下一个事件
                }
                sample = now
                if (now != null && watch.changes.value == seen && arrived(before, now) && !loading(now)) return@withTimeoutOrNull now
            }
            @Suppress("UNREACHABLE_CODE") null
        }
        if (early != null) return done(early, SettledBy.EVENT)

        // 到了固定时间还没有等到明确的变化。一直没动静、或者内容和刚才读到的一样，就是稳定的；还在变就再多看几次
        var current = controller.read()
        if (watch.changes.value == before.revision || current.modelText == sample?.modelText) return done(current, SettledBy.FIXED)
        repeat((config.extraReads - 1).coerceAtLeast(0)) {
            delay(config.stableMillis)
            val next = controller.read()
            if (next.modelText == current.modelText) return done(next, SettledBy.FIXED)
            current = next
        }
        return done(current, SettledBy.FIXED)
    }

    private suspend fun fixed(controller: ScreenController): ScreenSnapshot {
        delay(config.settleMillis)
        var cur = controller.read()
        repeat(config.extraReads) {
            delay(config.stableMillis)
            val next = controller.read()
            if (next.modelText == cur.modelText) return next
            cur = next
        }
        return cur
    }

    /** 打开应用要等到前台真的换了应用；别的动作看内容变没变，时钟和倒计时不算。 */
    private fun arrived(before: Before, now: ScreenSnapshot): Boolean =
        if (before.launching) before.foreground != null && now.packageName != before.foreground
        else before.screen == null || TargetCheck.steadyText(before.screen) != TargetCheck.steadyText(now)

    private fun loading(page: ScreenSnapshot) = page.nodes.any { node ->
        node.className.endsWith("ProgressBar") ||
            listOfNotNull(node.text, node.contentDescription).any { it.length <= LOADING_LABEL && LOADING.containsMatchIn(it) }
    }

    private companion object {
        /** 超过这么长的是正文，不是加载提示。 */
        const val LOADING_LABEL = 16
        val LOADING = Regex("加载中|正在加载|载入中|请稍候|请稍等|loading|please wait", RegexOption.IGNORE_CASE)
    }
}
