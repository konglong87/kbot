package com.konglong.kbot.core.routing

import com.konglong.kbot.core.model.ProviderKind

enum class ModelCapability { TEXT, VISION, TOOL_CALLING, REALTIME_AUDIO }
data class RoutedModel(val provider: ProviderKind, val model: String, val capabilities: Set<ModelCapability>)

class ModelRoutePolicy(private val candidates: List<RoutedModel>) {
    init { require(candidates.isNotEmpty()) }
    fun choose(required: Set<ModelCapability>, preferredProvider: ProviderKind? = null): RoutedModel? =
        candidates.firstOrNull { required.all(it.capabilities::contains) && (preferredProvider == null || it.provider == preferredProvider) }
            ?: candidates.firstOrNull { required.all(it.capabilities::contains) }
}

object ModelCapabilityCatalog {
    fun forModel(provider: ProviderKind, model: String): Set<ModelCapability> = when {
        provider == ProviderKind.FAKE -> setOf(ModelCapability.TEXT, ModelCapability.TOOL_CALLING)
        model.contains("vision", ignoreCase = true) || model.contains("vl", ignoreCase = true) -> setOf(ModelCapability.TEXT, ModelCapability.VISION, ModelCapability.TOOL_CALLING)
        model.contains("realtime", ignoreCase = true) -> setOf(ModelCapability.REALTIME_AUDIO)
        else -> setOf(ModelCapability.TEXT, ModelCapability.TOOL_CALLING)
    }
}
