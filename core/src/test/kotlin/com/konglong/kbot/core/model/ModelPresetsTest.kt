package com.konglong.kbot.core.model

import kotlin.test.Test
import kotlin.test.assertEquals

class ModelPresetsTest {
    @Test
    fun `free preset keeps openrouter route independent`() {
        assertEquals("https://openrouter.ai/api/v1", ModelPresets.OPENROUTER_FREE.baseUrl)
        assertEquals("openrouter/free", ModelPresets.OPENROUTER_FREE.model)
    }
}
