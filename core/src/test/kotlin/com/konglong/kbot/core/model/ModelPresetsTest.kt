package com.konglong.kbot.core.model

import kotlin.test.Test
import kotlin.test.assertEquals

class ModelPresetsTest {
    @Test
    fun `gpt preset contains only public connection metadata`() {
        assertEquals("https://api.example.com/v1", ModelPresets.GPT_56_SOL.baseUrl)
        assertEquals("gpt-5.6-sol", ModelPresets.GPT_56_SOL.model)
    }

    @Test
    fun `free preset keeps openrouter route independent`() {
        assertEquals("https://openrouter.ai/api/v1", ModelPresets.OPENROUTER_FREE.baseUrl)
        assertEquals("openrouter/free", ModelPresets.OPENROUTER_FREE.model)
    }
}
