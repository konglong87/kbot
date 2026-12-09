package com.konglong.kbot.core.tool

import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ToolRegistryTest {
    private fun tool(name: String, group: String) = object : Tool {
        override val spec = ToolSpec(name, "", JsonObject(emptyMap()), group)
        override suspend fun execute(call: ToolCall, context: ToolContext) = ToolResult.text("ok")
    }

    @Test
    fun `按组过滤`() {
        val r = ToolRegistry(listOf(tool("a", "phone"), tool("b", "web")))
        assertEquals(listOf("a"), r.forGroups(setOf("phone")).specs().map { it.name })
    }

    @Test
    fun `重名报错`() {
        assertFailsWith<IllegalArgumentException> { ToolRegistry(listOf(tool("a", "x"), tool("a", "y"))) }
    }
}
