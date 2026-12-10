package com.konglong.kbot.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.util.concurrent.ConcurrentHashMap

/**
 * 主模型 + 备用模型自动切换。按顺序试 [candidates]：一个出错就立刻换下一个，不在坏掉的模型上干等；
 * 全都失败时抛出一个错误交给智能体循环：只要有一个是可重试的（限流、过载等）就抛可重试的那个，让循环退避后再来一遍；
 * 否则抛第一个（主模型的）错误。
 *
 * 某个候选出错后会「冷却」[cooldownMillis]：冷却期间直接跳过它，免得每一步都先撞一次墙；
 * 冷却完了再回到主模型。所有候选都在冷却时，仍按原顺序全部试一遍。
 *
 * 上下文太长（[ModelException.Kind.CONTEXT_TOO_LONG]）也会换，备用模型的窗口可能更大。
 */
class FallbackModelProvider(
    private val candidates: List<Candidate>,
    private val cooldownMillis: Long = 60_000,
    /** 冷却状态：候选的 [Candidate.key] → 冷却到什么时候。传同一个 map 就能跨轮次共享。 */
    private val coolingUntil: MutableMap<String, Long> = ConcurrentHashMap(),
    private val clock: () -> Long = System::currentTimeMillis,
    /** 发生切换时回调：从哪个换到哪个、原因。用于提示用户或记日志。 */
    private val onSwitch: (from: Candidate, to: Candidate, reason: ModelException) -> Unit = { _, _, _ -> },
) : ModelProvider {

    /** 一个候选：用 [provider] 调 [model]。[label] 给人看，比如「glm-5.3」。 */
    data class Candidate(val provider: ModelProvider, val model: String, val label: String = model) {
        val key: String get() = "${provider.kind}/$model"
    }

    init {
        require(candidates.isNotEmpty()) { "至少要有一个模型" }
    }

    override val kind: ProviderKind get() = candidates.first().provider.kind

    /** 本次调用的尝试顺序：没在冷却的按原顺序在前，冷却中的排后面兜底。 */
    internal fun order(now: Long): List<Int> {
        val (ready, cooling) = candidates.indices.partition { (coolingUntil[candidates[it].key] ?: 0L) <= now }
        return ready + cooling
    }

    override fun stream(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        val errors = mutableListOf<ModelException>()
        var previous: Int? = null
        var lastError: ModelException? = null
        for (index in order(clock())) {
            val candidate = candidates[index]
            if (previous != null && lastError != null) onSwitch(candidates[previous], candidate, lastError)
            try {
                candidate.provider.stream(request.copy(model = candidate.model)).collect { emit(it) }
                coolingUntil.remove(candidate.key)
                return@flow
            } catch (e: ModelException) {
                coolingUntil[candidate.key] = clock() + cooldownMillis
                errors += e
                lastError = e
                previous = index
            }
        }
        throw errors.firstOrNull { it.retryable } ?: errors.firstOrNull() ?: ModelException(ModelException.Kind.UNKNOWN, "没有可用的模型")
    }
}
