package com.konglong.kbot.core.model

import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class ModelConnectivityTest {
    @Test fun probeUsesNoToolsAndReturnsSuccess() = runTest {
        var request: ModelRequest? = null
        val provider = object : ModelProvider {
            override val kind = ProviderKind.FAKE
            override fun stream(value: ModelRequest) = flow { request = value; emit(ModelStreamEvent.Completed(ModelResponse(ChatMessage.assistant("ok"), StopReason.END_TURN))) }
        }
        val result = ModelConnectivityChecker(ModelProviderFactory { provider }).check(ProviderConfig(ProviderKind.FAKE, "", defaultModel = "fake"))
        assertIs<ConnectivityResult.Success>(result); assertTrue(request!!.tools.isEmpty()); assertEquals(4, request!!.maxTokens)
    }
}
