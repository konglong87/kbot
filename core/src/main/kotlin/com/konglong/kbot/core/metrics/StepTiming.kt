package com.konglong.kbot.core.metrics

import com.konglong.kbot.core.model.Usage
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** 单调时钟，毫秒。只用来算时间差。 */
internal fun steadyMillis() = System.nanoTime() / 1_000_000L

/** 动作之后怎么判定界面稳定的：收到界面事件，还是按固定时间等。 */
enum class SettledBy { EVENT, FIXED }

/** 一次工具调用各段用时。全是毫秒，不含任何屏幕或对话内容。 */
data class ToolTiming(
    val name: String,
    val totalMs: Long,
    /** 等用户确认的时间。不算 kbot 的开销，单独列出来。 */
    val confirmMs: Long = 0,
    /** 把动作交给系统用的时间。 */
    val dispatchMs: Long? = null,
    /** 动作交出去之后，多久收到第一个界面事件。 */
    val firstChangeMs: Long? = null,
    /** 动作交出去之后，多久判定界面稳定并读好屏。 */
    val settleMs: Long? = null,
    val settledBy: SettledBy? = null,
) {
    fun line() = buildString {
        append("tool=$name totalMs=$totalMs")
        if (confirmMs > 0) append(" confirmMs=$confirmMs")
        dispatchMs?.let { append(" dispatchMs=$it") }
        settleMs?.let { append(" changeMs=$firstChangeMs settleMs=$it by=${settledBy?.name?.lowercase()}") }
    }
}

/** 任务里的一步：问一次模型，再执行它要的工具。 */
data class StepTiming(
    val step: Int,
    /** 从发出请求到收到模型的第一个输出；中途重试过的，从第一次请求算起。 */
    val firstOutputMs: Long?,
    /** 从发出请求到回复收完，含重试。 */
    val modelMs: Long,
    val tools: List<ToolTiming> = emptyList(),
    /** 这次请求的提示词有多长、多少来自缓存。数量由模型服务给出，没给就是空的。 */
    val usage: Usage = Usage(),
) {
    fun line() = (listOf(
        "step=$step firstOutputMs=$firstOutputMs modelMs=$modelMs " +
            "inputTokens=${usage.inputTokens} cacheRead=${usage.cacheReadTokens} cacheWrite=${usage.cacheWriteTokens}",
    ) + tools.map(ToolTiming::line)).joinToString(" | ")
}

/** 一轮任务的汇总：样本数、中位数和 95 分位。 */
object StepTimings {
    /** 说过命中情况的那几步里，提示词有多大比例来自缓存。 */
    private fun cache(reported: List<Usage>): String {
        if (reported.isEmpty()) return ""
        val read = reported.sumOf { it.cacheReadTokens ?: 0 }
        val total = reported.sumOf { it.inputTokens }
        return " cache[n=${reported.size} read=$read of=$total hit=${read * 100 / total}%]"
    }

    fun summary(steps: List<StepTiming>): String {
        val tools = steps.flatMap { it.tools }
        fun part(name: String, values: List<Long>) =
            if (values.isEmpty()) "" else " $name[n=${values.size} p50=${percentile(values, .50)} p95=${percentile(values, .95)}]"
        return "steps=${steps.size}" +
            part("firstOutputMs", steps.mapNotNull { it.firstOutputMs }) +
            part("modelMs", steps.map { it.modelMs }) +
            cache(steps.map { it.usage }.filter { it.cacheReadTokens != null && it.inputTokens > 0 }) +
            part("dispatchMs", tools.mapNotNull { it.dispatchMs }) +
            part("settleByEventMs", tools.filter { it.settledBy == SettledBy.EVENT }.mapNotNull { it.settleMs }) +
            part("settleByFixedMs", tools.filter { it.settledBy == SettledBy.FIXED }.mapNotNull { it.settleMs })
    }
}

internal fun percentile(values: List<Long>, p: Double): Long? =
    values.takeIf { it.isNotEmpty() }?.sorted()?.let { it[(kotlin.math.ceil(it.size * p).toInt() - 1).coerceIn(it.indices)] }

/** 执行工具时放进协程上下文，手机工具把自己各段的用时记在里面。没有放就不记。 */
class ActionProbe(val clock: () -> Long = ::steadyMillis) : AbstractCoroutineContextElement(ActionProbe) {
    companion object Key : CoroutineContext.Key<ActionProbe>

    private val startedAt = clock()
    @Volatile var confirmMs = 0L
    @Volatile var dispatchMs: Long? = null
    @Volatile var firstChangeMs: Long? = null
    @Volatile var settleMs: Long? = null
    @Volatile var settledBy: SettledBy? = null

    fun finish(name: String) = ToolTiming(name, clock() - startedAt, confirmMs, dispatchMs, firstChangeMs, settleMs, settledBy)
}
