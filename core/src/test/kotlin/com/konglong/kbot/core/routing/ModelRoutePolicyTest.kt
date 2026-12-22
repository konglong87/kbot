package com.konglong.kbot.core.routing

import com.konglong.kbot.core.model.ProviderKind
import kotlin.test.*

class ModelRoutePolicyTest {
    private val routes = ModelRoutePolicy(listOf(
        RoutedModel(ProviderKind.OPENAI_COMPATIBLE, "text", setOf(ModelCapability.TEXT, ModelCapability.TOOL_CALLING)),
        RoutedModel(ProviderKind.OPENAI_COMPATIBLE, "vision", setOf(ModelCapability.TEXT, ModelCapability.VISION, ModelCapability.TOOL_CALLING)),
    ))
    @Test fun visionDoesNotFallBackToTextOnly() { assertEquals("vision", routes.choose(setOf(ModelCapability.VISION))?.model) }
    @Test fun missingCapabilityIsExplicit() { assertNull(routes.choose(setOf(ModelCapability.REALTIME_AUDIO))) }
}
